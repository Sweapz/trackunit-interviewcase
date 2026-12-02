package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.DeviceEligibility;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateDeviceValidator.RejectionReason;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class BulkUpdateSnapshotService {
    private final BulkUpdateDeviceValidator deviceValidator;
    private final DeviceGateway gateway;

    public BulkUpdateSnapshotService(BulkUpdateDeviceValidator deviceValidator, DeviceGateway gateway) {
        this.deviceValidator = deviceValidator;
        this.gateway = gateway;
    }

    public List<DeviceSnapshot> capture(NormalizedBulkUpdateRequest request) {
        return deviceValidator.validate(request).stream()
                .map(device -> captureDevice(device, request.settingKey()))
                .toList();
    }

    private DeviceSnapshot captureDevice(DeviceEligibility device, String settingKey) {
        if (!device.eligible()) {
            return new DeviceSnapshot(device.serialNumber(), null, device.rejectionReason());
        }

        String previousValue = gateway.reportedSettings(device.serialNumber()).get(settingKey);
        return new DeviceSnapshot(device.serialNumber(), previousValue, null);
    }

    public record DeviceSnapshot(String serialNumber, String previousValue, RejectionReason rejectionReason) {
    }
}
