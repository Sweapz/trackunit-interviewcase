package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository.RevertHistoryRow;
import com.trackunit.devicemanagementcasechn.service.RevertCandidateEvaluator.Evaluation;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.ACTIVE_STATES;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;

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

        var storedDecisions = devices.stream()
                .map(device -> new StoredDecision(device, candidateEvaluator.evaluate(
                        device.getState(), device.getPreviousValue(), device.getReportedValue())))
                .toList();
        var historyBySerial = loadHistory(accountId, original.getSettingKey(), operationId, storedDecisions);

        return storedDecisions.stream()
                .map(decision -> evaluateDevice(decision, accountId, original.getSettingKey(),
                        historyBySerial.getOrDefault(decision.device().getSerialNumber(), List.of())))
                .toList();
    }

    private Map<String, List<RevertHistoryRow>> loadHistory(String accountId, String settingKey, UUID operationId,
                                                          List<StoredDecision> storedDecisions) {
        var candidateSerials = storedDecisions.stream()
                .filter(decision -> decision.evaluation().skipReason() == null)
                .map(decision -> decision.device().getSerialNumber())
                .toList();
        if (candidateSerials.isEmpty()) {
            return Map.of();
        }
        return deviceUpdates.findRevertHistory(accountId, settingKey, operationId, candidateSerials, ACTIVE_STATES)
                .stream().collect(Collectors.groupingBy(RevertHistoryRow::getSerialNumber));
    }

    private DeviceDecision evaluateDevice(StoredDecision storedDecision, String accountId, String settingKey,
                                          List<RevertHistoryRow> history) {
        var device = storedDecision.device();
        var candidate = storedDecision.evaluation();
        String serial = device.getSerialNumber();
        if (candidate.skipReason() != null) {
            return new DeviceDecision(serial, null, candidate.skipReason().name());
        }

        String historyReason = historySkipReason(device.getDispatchStartedAt(), history);
        if (historyReason != null) {
            return new DeviceDecision(serial, null, historyReason);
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

    private String historySkipReason(Instant originalDispatchStartedAt, List<RevertHistoryRow> history) {
        if (history.stream().anyMatch(row -> ACTIVE_STATES.contains(row.getState()))) {
            return "CONFLICTING_ACTIVE_UPDATE";
        }
        if (history.stream().anyMatch(row -> row.getState() == SUCCEEDED
                && !wasAcknowledgedBeforeOriginalDispatch(row.getAcknowledgedAt(), originalDispatchStartedAt))) {
            return "SUBSEQUENT_UPDATE";
        }
        if (history.stream().anyMatch(row -> row.getState() == TIMED_OUT)) {
            return "UNCERTAIN_UPDATE_HISTORY";
        }
        return null;
    }

    private boolean wasAcknowledgedBeforeOriginalDispatch(Instant acknowledgedAt, Instant originalDispatchStartedAt) {
        return acknowledgedAt != null && originalDispatchStartedAt != null
                && acknowledgedAt.isBefore(originalDispatchStartedAt);
    }

    private record StoredDecision(DeviceUpdateEntity device, Evaluation evaluation) {
    }

    public record DeviceDecision(String serialNumber, String restoreTarget, String skipReason) {
    }
}
