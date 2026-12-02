package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceAck;
import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicecase.gateway.GatewayUnavailableException;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockReset;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.trackunit.devicecase.gateway.AckStatus.APPLIED;
import static com.trackunit.devicecase.gateway.AckStatus.REJECTED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-dispatch-test",
        "bulk-update.scheduling.enabled=false"
})
class DeviceDispatchServiceTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String SETTING_KEY = "reportingIntervalSeconds";
    private static final String REQUESTED_VALUE = "45";

    @Autowired
    private DeviceDispatchService dispatch;

    @Autowired
    private BulkUpdateCreationService creation;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    // Keep the listener registration made during startup available to each test.
    @MockitoBean(reset = MockReset.NONE)
    private DeviceSimulator gateway;

    @Test
    void correlatesAnAcknowledgementThatArrivesBeforeSendReturns() throws Exception {
        String serial = "early-ack";
        String commandId = "early-ack-command";
        UUID operationId = createPendingDevice(serial);
        var listener = acknowledgementListener();
        var callback = new FutureTask<Void>(() ->
                listener.accept(new DeviceAck(commandId, serial, SETTING_KEY, APPLIED, "60", null, Instant.now())),
                null);
        var callbackThread = Thread.ofPlatform().daemon().unstarted(callback);
        when(gateway.send(serial, SETTING_KEY, REQUESTED_VALUE)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var claimed = loadDevice(operationId);
            assertThat(claimed.getState()).isEqualTo(DISPATCHING);
            assertThat(claimed.getCommandId()).isNull();
            callbackThread.start();
            await().atMost(Duration.ofSeconds(5)).until(() -> callbackThread.getState() == Thread.State.BLOCKED);
            return commandId;
        });

        dispatch.dispatch(loadDevice(operationId).getId());
        callback.get(5, TimeUnit.SECONDS);

        var completed = loadDevice(operationId);
        assertThat(completed.getState()).isEqualTo(SUCCEEDED);
        assertThat(completed.getCommandId()).isEqualTo(commandId);
        assertThat(completed.getRequestedValue()).isEqualTo(REQUESTED_VALUE);
        assertThat(completed.getReportedValue()).isEqualTo("60");
        assertThat(completed.getSentAt()).isNotNull();
        assertThat(completed.getAcknowledgedAt()).isBeforeOrEqualTo(completed.getSentAt());
        assertThat(completed.getCompletedAt()).isAfterOrEqualTo(completed.getSentAt());
    }

    @Test
    void ignoresMismatchedAndDuplicateAcknowledgements() {
        String serial = "rejected-ack";
        String commandId = "rejected-ack-command";
        UUID operationId = createPendingDevice(serial);
        when(gateway.send(serial, SETTING_KEY, REQUESTED_VALUE)).thenReturn(commandId);
        var listener = acknowledgementListener();

        dispatch.dispatch(loadDevice(operationId).getId());
        var sent = loadDevice(operationId);
        assertThat(sent.getState()).isEqualTo(SENT);
        assertThat(sent.getCommandId()).isEqualTo(commandId);
        listener.accept(new DeviceAck(commandId, "different-serial", SETTING_KEY, APPLIED, "60", null, Instant.now()));
        listener.accept(new DeviceAck(commandId, serial, "input1OffsetHours", APPLIED, "60", null, Instant.now()));
        assertThat(loadDevice(operationId).getVersion()).isEqualTo(sent.getVersion());
        assertThat(loadDevice(operationId).getState()).isEqualTo(SENT);

        listener.accept(new DeviceAck(commandId, serial, SETTING_KEY, REJECTED, null, "DEVICE_BUSY", Instant.now()));
        var rejected = loadDevice(operationId);
        assertThat(rejected.getState()).isEqualTo(FAILED);
        assertThat(rejected.getReason()).isEqualTo("DEVICE_BUSY");
        assertThat(rejected.getReportedValue()).isNull();
        listener.accept(new DeviceAck(commandId, serial, SETTING_KEY, REJECTED, null, "DEVICE_BUSY", Instant.now()));
        var afterDuplicate = loadDevice(operationId);
        assertThat(afterDuplicate.getVersion()).isEqualTo(rejected.getVersion());
        assertThat(afterDuplicate.getAcknowledgedAt()).isEqualTo(rejected.getAcknowledgedAt());
    }

    @Test
    void checksOwnershipAgainBeforeSending() {
        String serial = "ownership-changed";
        UUID operationId = createPendingDevice(serial);
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, "acc_other", "GW200", "1.0")));

        dispatch.dispatch(loadDevice(operationId).getId());

        verify(gateway, never()).send(serial, SETTING_KEY, REQUESTED_VALUE);
        var failed = loadDevice(operationId);
        assertThat(failed.getState()).isEqualTo(FAILED);
        assertThat(failed.getReason()).isEqualTo("DEVICE_NOT_AVAILABLE");
    }

    @Test
    void recordsKnownGatewayFailureWithoutRetrying() {
        String serial = "unavailable";
        UUID operationId = createPendingDevice(serial);
        when(gateway.send(serial, SETTING_KEY, REQUESTED_VALUE))
                .thenThrow(new GatewayUnavailableException("Unreachable"));

        dispatch.dispatch(loadDevice(operationId).getId());
        var failed = loadDevice(operationId);
        dispatch.dispatch(failed.getId());

        verify(gateway).send(serial, SETTING_KEY, REQUESTED_VALUE);
        assertThat(failed.getState()).isEqualTo(FAILED);
        assertThat(failed.getReason()).isEqualTo("GATEWAY_UNAVAILABLE");
        assertThat(failed.getCompletedAt()).isNotNull();
        assertThat(failed.getCommandId()).isNull();
    }

    @Test
    void leavesAnUncertainSendClaimedWithoutRetrying() {
        String serial = "uncertain";
        UUID operationId = createPendingDevice(serial);
        when(gateway.send(serial, SETTING_KEY, REQUESTED_VALUE)).thenThrow(new IllegalStateException("Unknown outcome"));
        UUID deviceUpdateId = loadDevice(operationId).getId();

        dispatch.dispatch(deviceUpdateId);
        dispatch.dispatch(deviceUpdateId);

        verify(gateway).send(serial, SETTING_KEY, REQUESTED_VALUE);
        var claimed = loadDevice(operationId);
        assertThat(claimed.getState()).isEqualTo(DISPATCHING);
        assertThat(claimed.getCommandId()).isNull();
        assertThat(claimed.getCompletedAt()).isNull();
    }

    private UUID createPendingDevice(String serial) {
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, ACCOUNT_ID, "GW200", "1.0")));
        when(gateway.reportedSettings(serial)).thenReturn(Map.of());
        return creation.create(ACCOUNT_ID, SETTING_KEY, REQUESTED_VALUE, List.of(serial));
    }

    private DeviceUpdateEntity loadDevice(UUID operationId) {
        return deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID).getFirst();
    }

    private Consumer<DeviceAck> acknowledgementListener() {
        ArgumentCaptor<Consumer<DeviceAck>> listener = ArgumentCaptor.captor();
        verify(gateway).onAck(listener.capture());
        return listener.getValue();
    }
}
