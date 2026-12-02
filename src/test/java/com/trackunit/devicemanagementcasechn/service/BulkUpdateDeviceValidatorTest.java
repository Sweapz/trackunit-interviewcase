package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceDirectory;
import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.DeviceEligibility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Optional;

import static com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.RejectionReason.DEVICE_NOT_AVAILABLE;
import static com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.RejectionReason.MODEL_NOT_SUPPORTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BulkUpdateDeviceValidatorTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String OWNED_SERIAL = "3456281";

    private final DeviceDirectory directory = mock(DeviceDirectory.class);
    private final BulkUpdateDeviceValidator validator = new BulkUpdateDeviceValidator(directory);

    @ParameterizedTest
    @CsvSource({
            "operatingMode, POWER_SAVE, TU600, true",
            "operatingMode, POWER_SAVE, TU700, true",
            "operatingMode, POWER_SAVE, GW200, false",
            "reportingIntervalSeconds, 60, TU600, true",
            "reportingIntervalSeconds, 60, TU700, true",
            "reportingIntervalSeconds, 60, GW200, true",
            "input1OffsetHours, 0, TU600, true",
            "input1OffsetHours, 0, TU700, true",
            "input1OffsetHours, 0, GW200, false"
    })
    void checksModelCompatibilityForOwnedDevices(String settingKey, String value, String model, boolean eligible) {
        when(directory.findDevice(OWNED_SERIAL))
                .thenReturn(Optional.of(new DeviceInfo(OWNED_SERIAL, ACCOUNT_ID, model, "1.0")));
        var request = new NormalizedBulkUpdateRequest(ACCOUNT_ID, settingKey, value, List.of(OWNED_SERIAL));

        assertThat(validator.validate(request)).singleElement().satisfies(result -> {
            assertThat(result.serialNumber()).isEqualTo(OWNED_SERIAL);
            assertThat(result.eligible()).isEqualTo(eligible);
            assertThat(result.rejectionReason()).isEqualTo(eligible ? null : MODEL_NOT_SUPPORTED);
        });
    }

    @Test
    void checksOwnershipBeforeModelAndPreservesResultsForTheWholeRequest() {
        String unknownSerial = "unknown";
        String foreignSerial = "foreign";
        String incompatibleSerial = "gateway";
        var foreignDevice = mock(DeviceInfo.class);
        when(foreignDevice.accountId()).thenReturn("acc_other");
        when(directory.findDevice(foreignSerial)).thenReturn(Optional.of(foreignDevice));
        when(directory.findDevice(unknownSerial)).thenReturn(Optional.empty());
        when(directory.findDevice(incompatibleSerial))
                .thenReturn(Optional.of(new DeviceInfo(incompatibleSerial, ACCOUNT_ID, "GW200", "1.0")));
        when(directory.findDevice(OWNED_SERIAL))
                .thenReturn(Optional.of(new DeviceInfo(OWNED_SERIAL, ACCOUNT_ID, "TU600", "1.0")));
        var request = new NormalizedBulkUpdateRequest(ACCOUNT_ID, "operatingMode", "POWER_SAVE",
                List.of(unknownSerial, incompatibleSerial, foreignSerial, OWNED_SERIAL));

        assertThat(validator.validate(request)).containsExactly(
                new DeviceEligibility(unknownSerial, DEVICE_NOT_AVAILABLE),
                new DeviceEligibility(incompatibleSerial, MODEL_NOT_SUPPORTED),
                new DeviceEligibility(foreignSerial, DEVICE_NOT_AVAILABLE),
                new DeviceEligibility(OWNED_SERIAL, null));
        verify(foreignDevice, never()).model();
    }
}
