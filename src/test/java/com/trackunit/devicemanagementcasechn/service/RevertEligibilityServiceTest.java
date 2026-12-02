package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import com.trackunit.devicemanagementcasechn.service.RevertEligibilityService.DeviceDecision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:revert-eligibility-test",
        "bulk-update.scheduling.enabled=false"
})
class RevertEligibilityServiceTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String OTHER_ACCOUNT_ID = "acc_other";
    private static final String SETTING_KEY = "operatingMode";
    private static final Instant ORIGINAL_DISPATCH = Instant.parse("2026-01-15T10:30:00Z");

    @Autowired
    private RevertEligibilityService service;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private DeviceSimulator gateway;

    @Test
    void requiresAnAccountId() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.evaluate(" ", UUID.randomUUID()))
                .withMessage("Account ID is required");
        verifyNoDeviceLookups();
    }

    @Test
    void treatsForeignOperationsTheSameAsMissingOperations() {
        UUID foreignOperation = insertOperation(OTHER_ACCOUNT_ID, null);
        insertDevice(foreignOperation, "foreign-original-device", SUCCEEDED, "ALWAYS_ON", "POWER_SAVE");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.evaluate(ACCOUNT_ID, UUID.randomUUID()))
                .withMessage("Bulk update not found");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.evaluate(ACCOUNT_ID, foreignOperation))
                .withMessage("Bulk update not found");
        verifyNoDeviceLookups();
    }

    @ParameterizedTest
    @EnumSource(value = DeviceUpdateState.class, names = {"PENDING", "DISPATCHING", "SENT"})
    void rejectsOriginalsWithAnActiveDevice(DeviceUpdateState state) {
        UUID operationId = insertOperation(ACCOUNT_ID, null);
        insertDevice(operationId, "confirmed", SUCCEEDED, "ALWAYS_ON", "POWER_SAVE");
        insertDevice(operationId, "active", state, "ALWAYS_ON", null);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.evaluate(ACCOUNT_ID, operationId))
                .withMessage("Bulk update is still in progress");
        verifyNoDeviceLookups();
    }

    @Test
    void rejectsRevertOfRevert() {
        UUID originalId = insertOperation(ACCOUNT_ID, null);
        UUID revertId = insertOperation(ACCOUNT_ID, originalId);
        insertDevice(revertId, "reverted-device", SUCCEEDED, "ALWAYS_ON", "POWER_SAVE");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.evaluate(ACCOUNT_ID, revertId))
                .withMessage("A revert operation cannot be reverted");
        verifyNoDeviceLookups();
    }

    @Test
    void comparesLiveSettingsWithActualAppliedValuesAfterEligibilityChecks() {
        UUID operationId = insertOperation(ACCOUNT_ID, null);
        for (String serial : List.of("matches", "changed", "unknown-current", "changed-owner", "incompatible")) {
            insertDevice(operationId, serial, SUCCEEDED, "ALWAYS_ON", "POWER_SAVE");
        }
        insertDevice(operationId, "no-op", SUCCEEDED, "POWER_SAVE", "POWER_SAVE");
        givenDevice("matches", ACCOUNT_ID, "TU600");
        givenDevice("changed", ACCOUNT_ID, "TU700");
        givenDevice("unknown-current", ACCOUNT_ID, "TU600");
        givenDevice("changed-owner", OTHER_ACCOUNT_ID, "TU600");
        givenDevice("incompatible", ACCOUNT_ID, "GW200");
        when(gateway.reportedSettings("matches")).thenReturn(Map.of(SETTING_KEY, "POWER_SAVE"));
        when(gateway.reportedSettings("changed")).thenReturn(Map.of(SETTING_KEY, "DEEP_SLEEP"));
        when(gateway.reportedSettings("unknown-current")).thenReturn(Map.of("reportingIntervalSeconds", "60"));

        assertThat(service.evaluate(ACCOUNT_ID, operationId)).containsExactlyInAnyOrder(
                new DeviceDecision("matches", "ALWAYS_ON", null),
                new DeviceDecision("changed", null, "CONFIGURATION_CHANGED"),
                new DeviceDecision("unknown-current", null, "CURRENT_VALUE_UNKNOWN"),
                new DeviceDecision("changed-owner", null, "DEVICE_NOT_AVAILABLE"),
                new DeviceDecision("incompatible", null, "MODEL_NOT_SUPPORTED"),
                new DeviceDecision("no-op", null, "NO_CHANGE"));
        verify(gateway).reportedSettings("matches");
        verify(gateway).reportedSettings("changed");
        verify(gateway).reportedSettings("unknown-current");
        verify(gateway, times(3)).reportedSettings(anyString());
        verify(gateway, never()).findDevice("no-op");
        verify(gateway, never()).send(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @EnumSource(value = DeviceUpdateState.class, names = {"PENDING", "DISPATCHING", "SENT"})
    void skipsCandidatesWithAnActiveUpdateForTheSameDeviceAndSetting(DeviceUpdateState state) {
        UUID operationId = insertOperation(ACCOUNT_ID, null);
        insertConfirmedDevice(operationId, "conflict", ORIGINAL_DISPATCH, ORIGINAL_DISPATCH.plusSeconds(5));
        UUID competingId = insertOperation(ACCOUNT_ID, null);
        insertDevice(competingId, "conflict", state, "POWER_SAVE", null);

        assertThat(service.evaluate(ACCOUNT_ID, operationId))
                .containsExactly(new DeviceDecision("conflict", null, "CONFLICTING_ACTIVE_UPDATE"));
        verifyNoDeviceLookups();
    }

    @Test
    void acceptsOnlyConfirmedHistoryThatCanBeProvenOlderAndSkipsUnresolvedTimeouts() {
        UUID operationId = insertOperation(ACCOUNT_ID, null);
        UUID historyId = insertOperation(ACCOUNT_ID, null);
        Instant earlierDispatch = ORIGINAL_DISPATCH.minusSeconds(60);
        for (String serial : List.of("older-success", "overlap", "equal-time", "missing-ack", "unresolved-timeout")) {
            insertConfirmedDevice(operationId, serial, ORIGINAL_DISPATCH, ORIGINAL_DISPATCH.plusSeconds(5));
        }
        insertConfirmedDevice(operationId, "missing-original-start", null, ORIGINAL_DISPATCH.plusSeconds(5));
        insertConfirmedDevice(historyId, "older-success", earlierDispatch, ORIGINAL_DISPATCH.minusSeconds(1));
        insertConfirmedDevice(historyId, "overlap", earlierDispatch, ORIGINAL_DISPATCH.plusSeconds(1));
        insertConfirmedDevice(historyId, "equal-time", earlierDispatch, ORIGINAL_DISPATCH);
        insertConfirmedDevice(historyId, "missing-ack", earlierDispatch, null);
        insertConfirmedDevice(historyId, "missing-original-start", earlierDispatch, ORIGINAL_DISPATCH.minusSeconds(1));
        insertDevice(historyId, "unresolved-timeout", TIMED_OUT, "ALWAYS_ON", null, earlierDispatch, null);
        givenDevice("older-success", ACCOUNT_ID, "TU600");
        when(gateway.reportedSettings("older-success")).thenReturn(Map.of(SETTING_KEY, "POWER_SAVE"));

        assertThat(service.evaluate(ACCOUNT_ID, operationId)).containsExactlyInAnyOrder(
                new DeviceDecision("older-success", "ALWAYS_ON", null),
                new DeviceDecision("overlap", null, "SUBSEQUENT_UPDATE"),
                new DeviceDecision("equal-time", null, "SUBSEQUENT_UPDATE"),
                new DeviceDecision("missing-ack", null, "SUBSEQUENT_UPDATE"),
                new DeviceDecision("missing-original-start", null, "SUBSEQUENT_UPDATE"),
                new DeviceDecision("unresolved-timeout", null, "UNCERTAIN_UPDATE_HISTORY"));
        verify(gateway).reportedSettings("older-success");
        verify(gateway, times(1)).reportedSettings(anyString());
    }

    @Test
    void ignoresOtherAccountsOtherSettingsAndKnownFailures() {
        String serial = "unrelated-history";
        UUID operationId = insertOperation(ACCOUNT_ID, null);
        insertConfirmedDevice(operationId, serial, ORIGINAL_DISPATCH, ORIGINAL_DISPATCH.plusSeconds(5));
        insertDevice(insertOperation(OTHER_ACCOUNT_ID, null), serial, PENDING, null, null);
        insertDevice(insertOperation(ACCOUNT_ID, "input1OffsetHours", null), serial, PENDING, null, null);
        insertDevice(insertOperation(ACCOUNT_ID, null), serial, FAILED, "POWER_SAVE", null);
        givenDevice(serial, ACCOUNT_ID, "TU600");
        when(gateway.reportedSettings(serial)).thenReturn(Map.of(SETTING_KEY, "POWER_SAVE"));

        assertThat(service.evaluate(ACCOUNT_ID, operationId))
                .containsExactly(new DeviceDecision(serial, "ALWAYS_ON", null));
        verify(gateway).reportedSettings(serial);
    }

    private UUID insertOperation(String accountId, UUID revertsOperationId) {
        return insertOperation(accountId, SETTING_KEY, revertsOperationId);
    }

    private UUID insertOperation(String accountId, String settingKey, UUID revertsOperationId) {
        UUID operationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at, reverts_bulk_update_id)
                VALUES (?, ?, ?, 'DEEP_SLEEP', CURRENT_TIMESTAMP, ?)
                """, operationId, accountId, settingKey, revertsOperationId);
        return operationId;
    }

    private void insertDevice(UUID operationId, String serial, DeviceUpdateState state, String previousValue,
                              String appliedValue) {
        insertDevice(operationId, serial, state, previousValue, appliedValue, null, null);
    }

    private void insertConfirmedDevice(UUID operationId, String serial, Instant startedAt, Instant acknowledgedAt) {
        insertDevice(operationId, serial, SUCCEEDED, "ALWAYS_ON", "POWER_SAVE", startedAt, acknowledgedAt);
    }

    private void insertDevice(UUID operationId, String serial, DeviceUpdateState state, String previousValue,
                              String appliedValue, Instant startedAt, Instant acknowledgedAt) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, previous_value, requested_value,
                    reported_value, state, created_at, updated_at, dispatch_started_at, acknowledged_at)
                VALUES (?, ?, ?, ?, 'DEEP_SLEEP', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, ?)
                """, UUID.randomUUID(), operationId, serial, previousValue, appliedValue, state.name(),
                startedAt, acknowledgedAt);
    }

    private void givenDevice(String serial, String accountId, String model) {
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, accountId, model, "1.0")));
    }

    private void verifyNoDeviceLookups() {
        verify(gateway, never()).findDevice(anyString());
        verify(gateway, never()).reportedSettings(anyString());
    }
}
