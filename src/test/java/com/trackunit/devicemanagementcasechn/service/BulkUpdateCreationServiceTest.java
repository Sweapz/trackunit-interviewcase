package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-creation-test",
        "bulk-update.scheduling.enabled=false"
})
class BulkUpdateCreationServiceTest {
    private static final String SETTING_KEY = "operatingMode";

    @Autowired
    private BulkUpdateCreationService service;

    @Autowired
    private BulkUpdateRepository bulkUpdates;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private DeviceSimulator simulator;

    @Test
    void commitsOperationAndDeviceRowsWithSnapshotsAndRejections() {
        String accountId = "acc_commit";
        String reportedSerial = "reported";
        String unreportedSerial = "unreported";
        String foreignSerial = "foreign";
        String incompatibleSerial = "gateway";
        givenDevice(reportedSerial, accountId, "TU600");
        givenDevice(unreportedSerial, accountId, "TU700");
        givenDevice(foreignSerial, "acc_other", "TU600");
        givenDevice(incompatibleSerial, accountId, "GW200");
        when(simulator.reportedSettings(reportedSerial)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return Map.of(SETTING_KEY, "ALWAYS_ON");
        });
        when(simulator.reportedSettings(unreportedSerial)).thenReturn(Map.of());

        var operationId = service.create(accountId, SETTING_KEY, "POWER_SAVE",
                List.of(reportedSerial, foreignSerial, unreportedSerial, reportedSerial, incompatibleSerial));

        assertThat(bulkUpdates.findByIdAndAccountId(operationId, accountId)).hasValueSatisfying(operation -> {
            assertThat(operation.getSettingKey()).isEqualTo(SETTING_KEY);
            assertThat(operation.getRequestedValue()).isEqualTo("POWER_SAVE");
        });
        assertThat(deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, accountId))
                .extracting(DeviceUpdateEntity::getSerialNumber, DeviceUpdateEntity::getState,
                        DeviceUpdateEntity::getPreviousValue, DeviceUpdateEntity::getReason)
                .containsExactlyInAnyOrder(
                        tuple(reportedSerial, PENDING, "ALWAYS_ON", null),
                        tuple(unreportedSerial, PENDING, null, null),
                        tuple(foreignSerial, REJECTED, null, "DEVICE_NOT_AVAILABLE"),
                        tuple(incompatibleSerial, REJECTED, null, "MODEL_NOT_SUPPORTED"));
    }

    @Test
    void rollsBackOperationAndDeviceRowsWhenADeviceInsertFails() {
        String accountId = "acc_rollback";
        givenDevice("rollback-valid", accountId, "TU600");
        givenDevice("rollback-invalid", accountId, "TU600");
        when(simulator.reportedSettings("rollback-valid")).thenReturn(Map.of());
        when(simulator.reportedSettings("rollback-invalid")).thenReturn(Map.of());

        jdbc.execute("""
                ALTER TABLE device_update ADD CONSTRAINT ck_test_device_insert
                CHECK (serial_number <> 'rollback-invalid')
                """);
        try {
            assertThatThrownBy(() -> service.create(accountId, SETTING_KEY, "POWER_SAVE",
                    List.of("rollback-valid", "rollback-invalid")))
                    .isInstanceOf(DataIntegrityViolationException.class);

            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM bulk_update WHERE account_id = ?", Integer.class, accountId)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM device_update WHERE serial_number IN ('rollback-valid', 'rollback-invalid')
                    """, Integer.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE device_update DROP CONSTRAINT ck_test_device_insert");
        }
    }

    @Test
    void concurrentRequestsAcceptTheSharedDeviceOnlyOnce() throws Exception {
        String accountId = "acc_concurrent";
        String sharedSerial = "shared";
        givenDevice(sharedSerial, accountId, "TU600");
        givenDevice("first-only", accountId, "TU600");
        givenDevice("second-only", accountId, "TU700");
        var bothRequestsReady = new CyclicBarrier(2);
        when(simulator.reportedSettings(sharedSerial)).thenAnswer(invocation -> {
            bothRequestsReady.await(5, TimeUnit.SECONDS);
            return Map.of(SETTING_KEY, "ALWAYS_ON");
        });
        when(simulator.reportedSettings("first-only")).thenReturn(Map.of());
        when(simulator.reportedSettings("second-only")).thenReturn(Map.of());

        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> service.create(accountId, SETTING_KEY, "POWER_SAVE",
                    List.of(sharedSerial, "first-only")));
            var second = executor.submit(() -> service.create(accountId, SETTING_KEY, "DEEP_SLEEP",
                    List.of(sharedSerial, "second-only")));
            var firstRows = deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(
                    first.get(10, TimeUnit.SECONDS), accountId);
            var secondRows = deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(
                    second.get(10, TimeUnit.SECONDS), accountId);

            assertThat(Stream.concat(firstRows.stream(), secondRows.stream()).toList())
                    .extracting(DeviceUpdateEntity::getSerialNumber, DeviceUpdateEntity::getState,
                            DeviceUpdateEntity::getPreviousValue, DeviceUpdateEntity::getReason)
                    .containsExactlyInAnyOrder(
                            tuple(sharedSerial, PENDING, "ALWAYS_ON", null),
                            tuple(sharedSerial, REJECTED, null, "CONFLICTING_ACTIVE_UPDATE"),
                            tuple("first-only", PENDING, null, null),
                            tuple("second-only", PENDING, null, null));
        } finally {
            executor.shutdownNow();
        }
    }

    private void givenDevice(String serial, String accountId, String model) {
        when(simulator.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, accountId, model, "1.0")));
    }
}
