package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.AckStatus;
import com.trackunit.devicecase.gateway.DeviceAck;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockReset;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.trackunit.devicecase.gateway.AckStatus.APPLIED;
import static com.trackunit.devicecase.gateway.AckStatus.REJECTED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-timeout-test",
        "bulk-update.scheduling.enabled=false"
})
class DispatchTimeoutSweepTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String SETTING_KEY = "reportingIntervalSeconds";
    private static final Instant OLD_DISPATCH = Instant.EPOCH;

    @Autowired
    private DispatchTimeoutSweep timeoutSweep;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // Keep the listener registration made during startup available to each test.
    @MockitoBean(reset = MockReset.NONE)
    private DeviceSimulator gateway;

    @Test
    void timesOutOnlyOverdueSentRowsUsingDispatchStart() {
        UUID operationId = insertOperation();
        Instant now = Instant.now();
        insertDevice(operationId, "overdue", SENT, OLD_DISPATCH, now);
        insertDevice(operationId, "recent", SENT, now.minusSeconds(30), now);
        insertDevice(operationId, "uncertain", DISPATCHING, OLD_DISPATCH, null);

        timeoutSweep.sweep();

        var rows = deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID);
        assertThat(rows).extracting(DeviceUpdateEntity::getSerialNumber, DeviceUpdateEntity::getState)
                .containsExactlyInAnyOrder(tuple("overdue", TIMED_OUT), tuple("recent", SENT),
                        tuple("uncertain", DISPATCHING));
        assertThat(rows).filteredOn(device -> device.getState() == TIMED_OUT).singleElement().satisfies(overdue -> {
            assertThat(overdue.getReason()).isEqualTo("ACK_TIMEOUT");
            assertThat(overdue.getTimedOutAt()).isNotNull().isEqualTo(overdue.getCompletedAt());
            assertThat(overdue.getUpdatedAt()).isEqualTo(overdue.getTimedOutAt());
            assertThat(overdue.getVersion()).isEqualTo(1L);
        });
    }

    @Test
    void acknowledgementFirstPreventsTimeout() {
        UUID operationId = insertOverdueDevice("ack-first");
        acknowledge(ack("ack-first", APPLIED, "60", null));

        timeoutSweep.sweep();

        var completed = loadDevice(operationId);
        assertThat(completed.getState()).isEqualTo(SUCCEEDED);
        assertThat(completed.getReportedValue()).isEqualTo("60");
        assertThat(completed.getTimedOutAt()).isNull();
        assertThat(completed.getVersion()).isEqualTo(1L);
    }

    @Test
    void timeoutFirstPreservesTimeoutTimestampAfterLateSuccessOrRejection() {
        UUID successId = insertOverdueDevice("late-success");
        UUID rejectionId = insertOverdueDevice("late-rejection");
        timeoutSweep.sweep();
        Instant successTimeout = loadDevice(successId).getTimedOutAt();
        Instant rejectionTimeout = loadDevice(rejectionId).getTimedOutAt();
        assertThat(successTimeout).isNotNull();
        assertThat(rejectionTimeout).isNotNull();

        var success = ack("late-success", APPLIED, "60", null);
        acknowledge(success);
        acknowledge(ack("late-rejection", REJECTED, null, "DEVICE_BUSY"));
        acknowledge(success);

        var applied = loadDevice(successId);
        assertThat(applied.getState()).isEqualTo(SUCCEEDED);
        assertThat(applied.getReportedValue()).isEqualTo("60");
        assertThat(applied.getReason()).isNull();
        assertThat(applied.getTimedOutAt()).isEqualTo(successTimeout);
        assertThat(applied.getVersion()).isEqualTo(2L);
        var rejected = loadDevice(rejectionId);
        assertThat(rejected.getState()).isEqualTo(FAILED);
        assertThat(rejected.getReason()).isEqualTo("DEVICE_BUSY");
        assertThat(rejected.getReportedValue()).isNull();
        assertThat(rejected.getTimedOutAt()).isEqualTo(rejectionTimeout);
        assertThat(rejected.getVersion()).isEqualTo(2L);
    }

    @Test
    void lateAcknowledgementKeepsCompletionAtOrAfterTheTimeout() {
        String serial = "earlier-processing-time";
        UUID operationId = insertOverdueDevice(serial);
        timeoutSweep.sweep();
        Instant timedOutAt = loadDevice(operationId).getTimedOutAt();
        Instant processingTime = timedOutAt.minusSeconds(1);
        Instant receiptTime = processingTime.minusSeconds(1);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> deviceUpdates.acknowledgeDevice(
                "command-" + serial, serial, SETTING_KEY, SUCCEEDED, "60", null, receiptTime, processingTime));

        var completed = loadDevice(operationId);
        assertThat(completed.getState()).isEqualTo(SUCCEEDED);
        assertThat(completed.getTimedOutAt()).isEqualTo(timedOutAt);
        assertThat(completed.getCompletedAt()).isEqualTo(timedOutAt);
        assertThat(completed.getUpdatedAt()).isEqualTo(timedOutAt);
        assertThat(completed.getAcknowledgedAt()).isEqualTo(receiptTime);
    }

    @Test
    void concurrentSweepAndAcknowledgementAlwaysRecordTheAcknowledgement() throws Exception {
        UUID operationId = insertOverdueDevice("race");
        var listener = acknowledgementListener();
        var ack = ack("race", APPLIED, "60", null);
        var ready = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);

        try {
            var sweep = executor.submit(() -> {
                ready.await(5, TimeUnit.SECONDS);
                timeoutSweep.sweep();
                return null;
            });
            var callback = executor.submit(() -> {
                ready.await(5, TimeUnit.SECONDS);
                listener.accept(ack);
                return null;
            });
            sweep.get(10, TimeUnit.SECONDS);
            callback.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        var completed = loadDevice(operationId);
        assertThat(completed.getState()).isEqualTo(SUCCEEDED);
        assertThat(completed.getReportedValue()).isEqualTo("60");
        assertThat(completed.getVersion()).isEqualTo(completed.getTimedOutAt() == null ? 1L : 2L);
    }

    private UUID insertOverdueDevice(String serial) {
        UUID operationId = insertOperation();
        insertDevice(operationId, serial, SENT, OLD_DISPATCH, OLD_DISPATCH.plusSeconds(1));
        return operationId;
    }

    private UUID insertOperation() {
        UUID operationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at)
                VALUES (?, ?, ?, '45', ?)
                """, operationId, ACCOUNT_ID, SETTING_KEY, OLD_DISPATCH);
        return operationId;
    }

    private void insertDevice(UUID operationId, String serial, DeviceUpdateState state, Instant startedAt, Instant sentAt) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, requested_value, command_id, state,
                    created_at, updated_at, dispatch_started_at, sent_at)
                VALUES (?, ?, ?, '45', ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), operationId, serial, sentAt == null ? null : "command-" + serial, state.name(),
                startedAt, startedAt, startedAt, sentAt);
    }

    private DeviceUpdateEntity loadDevice(UUID operationId) {
        return deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID).getFirst();
    }

    private DeviceAck ack(String serial, AckStatus status, String value, String reason) {
        return new DeviceAck("command-" + serial, serial, SETTING_KEY, status, value, reason, Instant.now());
    }

    private void acknowledge(DeviceAck ack) {
        acknowledgementListener().accept(ack);
    }

    private Consumer<DeviceAck> acknowledgementListener() {
        ArgumentCaptor<Consumer<DeviceAck>> listener = ArgumentCaptor.captor();
        verify(gateway).onAck(listener.capture());
        return listener.getValue();
    }
}
