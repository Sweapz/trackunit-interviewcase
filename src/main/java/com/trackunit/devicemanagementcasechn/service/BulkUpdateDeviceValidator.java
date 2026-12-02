package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceDirectory;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class BulkUpdateDeviceValidator {
    private final DeviceDirectory directory;

    public BulkUpdateDeviceValidator(DeviceDirectory directory) {
        this.directory = directory;
    }

    public List<DeviceEligibility> validate(NormalizedBulkUpdateRequest request) {
        return request.serialNumbers().stream()
                .map(serial -> validateDevice(serial, request.accountId(), request.settingKey()))
                .toList();
    }

    private DeviceEligibility validateDevice(String serial, String accountId, String settingKey) {
        var ownedDevice = directory.findDevice(serial)
                .filter(device -> accountId.equals(device.accountId()));
        if (ownedDevice.isEmpty()) {
            return new DeviceEligibility(serial, RejectionReason.DEVICE_NOT_AVAILABLE);
        }

        if (!supportsSetting(ownedDevice.get().model(), settingKey)) {
            return new DeviceEligibility(serial, RejectionReason.MODEL_NOT_SUPPORTED);
        }
        return new DeviceEligibility(serial, null);
    }

    private boolean supportsSetting(String model, String settingKey) {
        boolean isTuModel = "TU600".equals(model) || "TU700".equals(model);
        return switch (settingKey) {
            case "operatingMode", "input1OffsetHours" -> isTuModel;
            case "reportingIntervalSeconds" -> isTuModel || "GW200".equals(model);
            default -> false;
        };
    }

    public record DeviceEligibility(String serialNumber, RejectionReason rejectionReason) {
        public boolean eligible() {
            return rejectionReason == null;
        }
    }

    public enum RejectionReason {
        DEVICE_NOT_AVAILABLE,
        MODEL_NOT_SUPPORTED
    }
}
