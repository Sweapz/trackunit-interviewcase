package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceAck;
import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockReset;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static com.trackunit.devicecase.gateway.AckStatus.APPLIED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SKIPPED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:revert-persistence-test",
        "bulk-update.scheduling.enabled=false"
})
class BulkUpdateRevertServiceTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String SETTING_KEY = "reportingIntervalSeconds";
    private static final Instant ORIGINAL_DISPATCH = Instant.parse("2026-01-15T10:30:00Z");

    @Autowired
    private BulkUpdateRevertService reverts;

    @Autowired
    private BulkUpdateCreationService creation;

    @Autowired
    private BulkUpdateRepository bulkUpdates;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private JdbcTemplate jdbc;

    // Keep the listener registration made during startup available to each test.
    @MockitoBean(reset = MockReset.NONE)
    private DeviceSimulator gateway;

    @Test
    void commitsLinkedOperationWithIndividualTargetsAndSkipReasons() {
        UUID originalId = insertOriginal();
        insertDevice(originalId, "first-target", SUCCEEDED, "30", "120");
        insertDevice(originalId, "second-target", SUCCEEDED, "60", "120");
        insertDevice(originalId, "changed", SUCCEEDED, "90", "120");
        givenReportedValue("first-target", "120");
        givenReportedValue("second-target", "120");
        givenReportedValue("changed", "180");

        UUID revertId = reverts.revert(ACCOUNT_ID, originalId);

        assertThat(bulkUpdates.findByIdAndAccountId(revertId, ACCOUNT_ID)).hasValueSatisfying(revert -> {
            assertThat(revert.getRevertsBulkUpdateId()).isEqualTo(originalId);
            assertThat(revert.getSettingKey()).isEqualTo(SETTING_KEY);
            assertThat(revert.getRequestedValue()).isNull();
        });
        assertThat(loadDevices(revertId)).extracting(DeviceUpdateEntity::getSerialNumber, DeviceUpdateEntity::getState,
                        DeviceUpdateEntity::getRequestedValue, DeviceUpdateEntity::getPreviousValue,
                        DeviceUpdateEntity::getReason)
                .containsExactlyInAnyOrder(
                        tuple("first-target", PENDING, "30", "120", null),
                        tuple("second-target", PENDING, "60", "120", null),
                        tuple("changed", SKIPPED, null, null, "CONFIGURATION_CHANGED"));
    }

    @ParameterizedTest
    @CsvSource({
            "false, CONFLICTING_ACTIVE_UPDATE",
            "true, SUBSEQUENT_UPDATE"
    })
    void rechecksUpdatesThatAppearDuringTheLiveSettingsRead(boolean completes, String expectedReason) throws Exception {
        String serial = "recheck-" + completes;
        UUID originalId = insertOriginal();
        insertDevice(originalId, serial, SUCCEEDED, "60", "120");
        givenDevice(serial);
        var firstRead = new AtomicBoolean(true);
        var revertReading = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        when(gateway.reportedSettings(serial)).thenAnswer(invocation -> {
            if (firstRead.getAndSet(false)) {
                revertReading.countDown();
                assertThat(proceed.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return Map.of(SETTING_KEY, "120");
        });

        var executor = Executors.newSingleThreadExecutor();
        try {
            var revert = executor.submit(() -> reverts.revert(ACCOUNT_ID, originalId));
            assertThat(revertReading.await(5, TimeUnit.SECONDS)).isTrue();
            UUID competingId = creation.create(ACCOUNT_ID, SETTING_KEY, "180", List.of(serial));
            if (completes) {
                jdbc.update("""
                        UPDATE device_update SET state = 'SUCCEEDED', acknowledged_at = CURRENT_TIMESTAMP
                        WHERE bulk_update_id = ?
                        """, competingId);
            }
            proceed.countDown();

            assertThat(loadDevices(revert.get(10, TimeUnit.SECONDS))).singleElement().satisfies(device -> {
                assertThat(device.getState()).isEqualTo(SKIPPED);
                assertThat(device.getRequestedValue()).isNull();
                assertThat(device.getReason()).isEqualTo(expectedReason);
            });
        } finally {
            proceed.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentRequestsReturnTheSameRevertWithOneSetOfRows() throws Exception {
        String serial = "concurrent-revert";
        UUID originalId = insertOriginal();
        insertDevice(originalId, serial, SUCCEEDED, "60", "120");
        givenDevice(serial);
        var bothReading = new CyclicBarrier(2);
        when(gateway.reportedSettings(serial)).thenAnswer(invocation -> {
            bothReading.await(5, TimeUnit.SECONDS);
            return Map.of(SETTING_KEY, "120");
        });

        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> reverts.revert(ACCOUNT_ID, originalId));
            var second = executor.submit(() -> reverts.revert(ACCOUNT_ID, originalId));
            UUID revertId = first.get(10, TimeUnit.SECONDS);

            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(revertId);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bulk_update WHERE reverts_bulk_update_id = ?",
                    Integer.class, originalId)).isEqualTo(1);
            assertThat(loadDevices(revertId)).singleElement().satisfies(device -> {
                assertThat(device.getState()).isEqualTo(PENDING);
                assertThat(device.getRequestedValue()).isEqualTo("60");
            });
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void repeatedRequestKeepsExistingRowsAfterLateAcknowledgement() {
        String serial = "late-original";
        UUID originalId = insertOriginal();
        insertDevice(originalId, serial, TIMED_OUT, "60", null);

        UUID revertId = reverts.revert(ACCOUNT_ID, originalId);
        var skippedBefore = loadDevices(revertId).getFirst();
        assertThat(skippedBefore.getState()).isEqualTo(SKIPPED);
        assertThat(skippedBefore.getReason()).isEqualTo("ORIGINAL_NOT_CONFIRMED");

        ArgumentCaptor<Consumer<DeviceAck>> listener = ArgumentCaptor.captor();
        verify(gateway).onAck(listener.capture());
        listener.getValue().accept(new DeviceAck("command-" + serial, serial, SETTING_KEY,
                APPLIED, "120", null, Instant.now()));
        assertThat(loadDevices(originalId).getFirst().getState()).isEqualTo(SUCCEEDED);

        assertThat(reverts.revert(ACCOUNT_ID, originalId)).isEqualTo(revertId);
        assertThat(loadDevices(revertId)).singleElement().satisfies(device -> {
            assertThat(device.getId()).isEqualTo(skippedBefore.getId());
            assertThat(device.getState()).isEqualTo(SKIPPED);
            assertThat(device.getReason()).isEqualTo("ORIGINAL_NOT_CONFIRMED");
            assertThat(device.getRequestedValue()).isNull();
        });
        verify(gateway, never()).findDevice(serial);
        verify(gateway, never()).reportedSettings(serial);
    }

    private List<DeviceUpdateEntity> loadDevices(UUID operationId) {
        return deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID);
    }

    private UUID insertOriginal() {
        UUID operationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at)
                VALUES (?, ?, ?, '120', ?)
                """, operationId, ACCOUNT_ID, SETTING_KEY, ORIGINAL_DISPATCH.minusSeconds(1));
        return operationId;
    }

    private void insertDevice(UUID operationId, String serial, DeviceUpdateState state, String previousValue,
                              String appliedValue) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, previous_value, requested_value,
                    reported_value, command_id, state, created_at, updated_at, dispatch_started_at,
                    acknowledged_at, timed_out_at)
                VALUES (?, ?, ?, ?, '120', ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), operationId, serial, previousValue, appliedValue, "command-" + serial,
                state.name(), ORIGINAL_DISPATCH, ORIGINAL_DISPATCH, ORIGINAL_DISPATCH,
                state == SUCCEEDED ? ORIGINAL_DISPATCH.plusSeconds(5) : null,
                state == TIMED_OUT ? ORIGINAL_DISPATCH.plusSeconds(120) : null);
    }

    private void givenDevice(String serial) {
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, ACCOUNT_ID, "TU600", "1.0")));
    }

    private void givenReportedValue(String serial, String value) {
        givenDevice(serial);
        when(gateway.reportedSettings(serial)).thenReturn(Map.of(SETTING_KEY, value));
    }
}
