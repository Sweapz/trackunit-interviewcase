package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SKIPPED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:revert-dispatch-test",
        "bulk-update.scheduling.enabled=false"
})
class RevertDispatchTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String SETTING_KEY = "operatingMode";

    @Autowired
    private BulkUpdateCreationService creation;

    @Autowired
    private BulkUpdateRevertService reverts;

    @Autowired
    private DeviceDispatchService dispatcher;

    @MockitoSpyBean
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private DeviceSimulator gateway;

    @Test
    void sendsStoredRestoreTargetWhenTheAppliedValueStillMatches() {
        String serial = "matching-revert";
        UUID revertId = createPendingRevert(serial);
        when(gateway.reportedSettings(serial)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return Map.of(SETTING_KEY, "POWER_SAVE");
        });
        when(gateway.send(serial, SETTING_KEY, "ALWAYS_ON")).thenReturn("restore-command");

        dispatch(revertId);

        verify(gateway).reportedSettings(serial);
        verify(gateway).send(serial, SETTING_KEY, "ALWAYS_ON");
        var sent = loadDevice(revertId);
        assertThat(sent.getState()).isEqualTo(SENT);
        assertThat(sent.getCommandId()).isEqualTo("restore-command");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "MISSING", value = {
            "DEEP_SLEEP, CONFIGURATION_CHANGED",
            "MISSING, CURRENT_VALUE_UNKNOWN"
    })
    void skipsWhenTheAppliedValueCannotBeConfirmed(String currentValue, String reason) {
        String serial = "current-" + reason;
        UUID revertId = createPendingRevert(serial);
        Map<String, String> settings = currentValue == null ? Map.of("input1OffsetHours", "0")
                : Map.of(SETTING_KEY, currentValue);
        when(gateway.reportedSettings(serial)).thenReturn(settings);

        dispatch(revertId);

        verify(gateway).reportedSettings(serial);
        assertStopped(revertId, serial, SKIPPED, reason);
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING, CONFLICTING_ACTIVE_UPDATE",
            "SUCCEEDED, SUBSEQUENT_UPDATE"
    })
    void skipsWhenNewLocalHistoryMakesTheRevertUnsafe(DeviceUpdateState state, String reason) {
        String serial = "history-" + state;
        UUID revertId = createPendingRevert(serial);
        UUID competingId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at)
                VALUES (?, ?, ?, 'DEEP_SLEEP', CURRENT_TIMESTAMP)
                """, competingId, ACCOUNT_ID, SETTING_KEY);
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, state, created_at, updated_at, acknowledged_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), competingId, serial, state.name());

        dispatch(revertId);

        verify(gateway, never()).reportedSettings(serial);
        assertStopped(revertId, serial, SKIPPED, reason);
    }

    @ParameterizedTest
    @CsvSource({
            "acc_other, TU600, DEVICE_NOT_AVAILABLE",
            "acc_nordbyg, GW200, MODEL_NOT_SUPPORTED"
    })
    void skipsWhenOwnershipOrCompatibilityChanges(String accountId, String model, String reason) {
        String serial = "directory-" + reason;
        UUID revertId = createPendingRevert(serial);
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, accountId, model, "1.0")));

        dispatch(revertId);

        verify(gateway, never()).reportedSettings(serial);
        assertStopped(revertId, serial, SKIPPED, reason);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recordsTerminalFailureWhenARevalidationLookupThrows(boolean directoryFails) {
        String serial = "lookup-failure-" + directoryFails;
        UUID revertId = createPendingRevert(serial);
        var failure = new IllegalStateException("Lookup unavailable");
        if (directoryFails) {
            when(gateway.findDevice(serial)).thenThrow(failure);
        } else {
            when(gateway.reportedSettings(serial)).thenThrow(failure);
        }

        dispatch(revertId);

        assertStopped(revertId, serial, FAILED,
                directoryFails ? "DEVICE_DIRECTORY_LOOKUP_FAILED" : "REPORTED_SETTINGS_LOOKUP_FAILED");
    }

    @Test
    void recordsTerminalFailureWhenRevertHistoryReadThrows() {
        String serial = "history-read-failure";
        UUID revertId = createPendingRevert(serial);
        doThrow(new DataAccessResourceFailureException("History read unavailable"))
                .when(deviceUpdates).findRevertHistory(
                        eq(ACCOUNT_ID), eq(SETTING_KEY), anyCollection(), eq(List.of(serial)), anyCollection());

        dispatch(revertId);

        verify(gateway, never()).reportedSettings(serial);
        assertStopped(revertId, serial, FAILED, "REVERT_HISTORY_LOOKUP_FAILED");
    }

    private UUID createPendingRevert(String serial) {
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, ACCOUNT_ID, "TU600", "1.0")));
        when(gateway.reportedSettings(serial))
                .thenReturn(Map.of(SETTING_KEY, "ALWAYS_ON"), Map.of(SETTING_KEY, "POWER_SAVE"));
        UUID originalId = creation.create(ACCOUNT_ID, SETTING_KEY, "DEEP_SLEEP", List.of(serial));
        jdbc.update("""
                UPDATE device_update
                SET state = 'SUCCEEDED', reported_value = 'POWER_SAVE', dispatch_started_at = CURRENT_TIMESTAMP,
                    acknowledged_at = CURRENT_TIMESTAMP
                WHERE bulk_update_id = ?
                """, originalId);

        UUID revertId = reverts.revert(ACCOUNT_ID, originalId);
        assertThat(loadDevice(revertId).getState()).isEqualTo(PENDING);
        clearInvocations(gateway);
        return revertId;
    }

    private void dispatch(UUID revertId) {
        dispatcher.dispatch(loadDevice(revertId).getId());
    }

    private DeviceUpdateEntity loadDevice(UUID operationId) {
        return deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID).getFirst();
    }

    private void assertStopped(UUID revertId, String serial, DeviceUpdateState state, String reason) {
        verify(gateway, never()).send(eq(serial), anyString(), anyString());
        var device = loadDevice(revertId);
        assertThat(device.getState()).isEqualTo(state);
        assertThat(device.getReason()).isEqualTo(reason);
        assertThat(device.getCompletedAt()).isNotNull();
        assertThat(device.getCommandId()).isNull();
    }
}
