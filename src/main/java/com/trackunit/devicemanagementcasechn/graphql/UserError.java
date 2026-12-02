package com.trackunit.devicemanagementcasechn.graphql;

import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService.BulkUpdateDeviceView;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SKIPPED;

public record UserError(String code, String message, String serialNumber) {
    static UserError forDevice(BulkUpdateDeviceView device) {
        String message = switch (device.reason()) {
            case "DEVICE_NOT_AVAILABLE" -> "Device is not available";
            case "MODEL_NOT_SUPPORTED" -> "Device model does not support this setting";
            case "CONFLICTING_ACTIVE_UPDATE" -> "Device already has an active update for this setting";
            case "ORIGINAL_NOT_CONFIRMED" -> "Original update was not confirmed";
            case "PREVIOUS_VALUE_UNKNOWN" -> "Previous value is unknown";
            case "APPLIED_VALUE_UNKNOWN" -> "Originally applied value is unknown";
            case "NO_CHANGE" -> "Original update did not change the setting";
            case "SUBSEQUENT_UPDATE" -> "A competing update may have changed the setting";
            case "UNCERTAIN_UPDATE_HISTORY" -> "A command for this setting has an uncertain outcome";
            case "CURRENT_VALUE_UNKNOWN" -> "Current reported value is unknown";
            case "CONFIGURATION_CHANGED" -> "Current reported value differs from the original applied value";
            default -> device.state() == SKIPPED ? "Device revert was skipped" : "Device update was rejected";
        };
        return new UserError(device.reason(), message, device.serialNumber());
    }
}
