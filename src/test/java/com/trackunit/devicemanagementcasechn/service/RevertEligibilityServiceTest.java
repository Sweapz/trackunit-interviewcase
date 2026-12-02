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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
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

    private UUID insertOperation(String accountId, UUID revertsOperationId) {
        UUID operationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at, reverts_bulk_update_id)
                VALUES (?, ?, ?, 'DEEP_SLEEP', CURRENT_TIMESTAMP, ?)
                """, operationId, accountId, SETTING_KEY, revertsOperationId);
        return operationId;
    }

    private void insertDevice(UUID operationId, String serial, DeviceUpdateState state, String previousValue,
                              String appliedValue) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, previous_value, requested_value,
                    reported_value, state, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'DEEP_SLEEP', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), operationId, serial, previousValue, appliedValue, state.name());
    }

    private void givenDevice(String serial, String accountId, String model) {
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, accountId, model, "1.0")));
    }

    private void verifyNoDeviceLookups() {
        verify(gateway, never()).findDevice(anyString());
        verify(gateway, never()).reportedSettings(anyString());
    }
}
