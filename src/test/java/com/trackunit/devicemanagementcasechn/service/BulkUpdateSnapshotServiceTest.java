package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceDirectory;
import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateSnapshotService.DeviceSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.RejectionReason.DEVICE_NOT_AVAILABLE;
import static com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.RejectionReason.MODEL_NOT_SUPPORTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class BulkUpdateSnapshotServiceTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private final DeviceDirectory directory = mock(DeviceDirectory.class);
    private final DeviceGateway gateway = mock(DeviceGateway.class);
    private final BulkUpdateSnapshotService service =
            new BulkUpdateSnapshotService(new BulkUpdateDeviceValidator(directory), gateway);

    @Test
    void capturesReportedValuesOnlyForEligibleDevicesAndKeepsMissingValuesUnknown() {
        String settingKey = "operatingMode";
        String reportedSerial = "3456281";
        String unreportedSerial = "3458520";
        String unknownSerial = "unknown";
        String foreignSerial = "foreign";
        String incompatibleSerial = "gateway";
        givenDevice(reportedSerial, ACCOUNT_ID, "TU600");
        givenDevice(unreportedSerial, ACCOUNT_ID, "TU700");
        givenDevice(foreignSerial, "acc_other", "TU600");
        givenDevice(incompatibleSerial, ACCOUNT_ID, "GW200");
        when(directory.findDevice(unknownSerial)).thenReturn(Optional.empty());
        when(gateway.reportedSettings(reportedSerial)).thenReturn(Map.of(settingKey, "ALWAYS_ON"));
        when(gateway.reportedSettings(unreportedSerial)).thenReturn(Map.of("reportingIntervalSeconds", "60"));
        var request = new NormalizedBulkUpdateRequest(ACCOUNT_ID, settingKey, "POWER_SAVE",
                List.of(unknownSerial, reportedSerial, foreignSerial, incompatibleSerial, unreportedSerial));

        assertThat(service.capture(request)).containsExactly(
                new DeviceSnapshot(unknownSerial, null, DEVICE_NOT_AVAILABLE),
                new DeviceSnapshot(reportedSerial, "ALWAYS_ON", null),
                new DeviceSnapshot(foreignSerial, null, DEVICE_NOT_AVAILABLE),
                new DeviceSnapshot(incompatibleSerial, null, MODEL_NOT_SUPPORTED),
                new DeviceSnapshot(unreportedSerial, null, null));
        verify(gateway).reportedSettings(reportedSerial);
        verify(gateway).reportedSettings(unreportedSerial);
        verifyNoMoreInteractions(gateway);
    }

    private void givenDevice(String serial, String accountId, String model) {
        when(directory.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, accountId, model, "1.0")));
    }
}
