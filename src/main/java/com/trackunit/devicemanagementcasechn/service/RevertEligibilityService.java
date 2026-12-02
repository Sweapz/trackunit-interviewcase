package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.ACTIVE_STATES;

@Service
public class RevertEligibilityService {
    private final BulkUpdateRepository bulkUpdates;
    private final DeviceUpdateRepository deviceUpdates;
    private final RevertCandidateEvaluator candidateEvaluator;
    private final BulkUpdateDeviceValidator deviceValidator;
    private final DeviceGateway gateway;

    public RevertEligibilityService(BulkUpdateRepository bulkUpdates, DeviceUpdateRepository deviceUpdates,
                                    RevertCandidateEvaluator candidateEvaluator, BulkUpdateDeviceValidator deviceValidator,
                                    DeviceGateway gateway) {
        this.bulkUpdates = bulkUpdates;
        this.deviceUpdates = deviceUpdates;
        this.candidateEvaluator = candidateEvaluator;
        this.deviceValidator = deviceValidator;
        this.gateway = gateway;
    }

    public List<DeviceDecision> evaluate(String accountId, UUID operationId) {
        if (accountId == null || accountId.isBlank()) {
            throw new IllegalArgumentException("Account ID is required");
        }
        var original = bulkUpdates.findByIdAndAccountId(operationId, accountId)
                .orElseThrow(() -> new IllegalArgumentException("Bulk update not found"));
        if (original.getRevertsBulkUpdateId() != null) {
            throw new IllegalArgumentException("A revert operation cannot be reverted");
        }

        var devices = deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, accountId);
        if (devices.stream().anyMatch(device -> ACTIVE_STATES.contains(device.getState()))) {
            throw new IllegalArgumentException("Bulk update is still in progress");
        }

        return devices.stream()
                .map(device -> evaluateDevice(device, accountId, original.getSettingKey()))
                .toList();
    }

    private DeviceDecision evaluateDevice(DeviceUpdateEntity device, String accountId, String settingKey) {
        String serial = device.getSerialNumber();
        var candidate = candidateEvaluator.evaluate(device.getState(), device.getPreviousValue(), device.getReportedValue());
        if (candidate.skipReason() != null) {
            return new DeviceDecision(serial, null, candidate.skipReason().name());
        }

        var eligibility = deviceValidator.validateDevice(serial, accountId, settingKey);
        if (!eligibility.eligible()) {
            return new DeviceDecision(serial, null, eligibility.rejectionReason().name());
        }

        String currentValue = gateway.reportedSettings(serial).get(settingKey);
        if (currentValue == null) {
            return new DeviceDecision(serial, null, "CURRENT_VALUE_UNKNOWN");
        }
        if (!currentValue.equals(device.getReportedValue())) {
            return new DeviceDecision(serial, null, "CONFIGURATION_CHANGED");
        }
        return new DeviceDecision(serial, candidate.restoreTarget(), null);
    }

    public record DeviceDecision(String serialNumber, String restoreTarget, String skipReason) {
    }
}
