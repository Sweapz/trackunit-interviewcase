package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository.RevertHistoryRow;
import com.trackunit.devicemanagementcasechn.service.RevertCandidateEvaluator.Evaluation;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.ACTIVE_STATES;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static com.trackunit.devicemanagementcasechn.service.RevertRequestException.Code.ACCOUNT_ID_REQUIRED;
import static com.trackunit.devicemanagementcasechn.service.RevertRequestException.Code.BULK_UPDATE_NOT_FOUND;
import static com.trackunit.devicemanagementcasechn.service.RevertRequestException.Code.ORIGINAL_IN_PROGRESS;
import static com.trackunit.devicemanagementcasechn.service.RevertRequestException.Code.REVERT_OF_REVERT;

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
        return prepare(requireOriginal(accountId, operationId)).stream().map(PreparedDevice::decision).toList();
    }

    BulkUpdateEntity requireOriginal(String accountId, UUID operationId) {
        if (accountId == null || accountId.isBlank()) {
            throw new RevertRequestException(ACCOUNT_ID_REQUIRED);
        }
        var original = bulkUpdates.findByIdAndAccountId(operationId, accountId)
                .orElseThrow(() -> new RevertRequestException(BULK_UPDATE_NOT_FOUND));
        if (original.getRevertsBulkUpdateId() != null) {
            throw new RevertRequestException(REVERT_OF_REVERT);
        }
        return original;
    }

    List<PreparedDevice> prepare(BulkUpdateEntity original) {
        var devices = deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(
                original.getId(), original.getAccountId());
        if (devices.stream().anyMatch(device -> ACTIVE_STATES.contains(device.getState()))) {
            throw new RevertRequestException(ORIGINAL_IN_PROGRESS);
        }

        var storedDecisions = devices.stream()
                .map(device -> new StoredDecision(device, candidateEvaluator.evaluate(
                        device.getState(), device.getPreviousValue(), device.getReportedValue())))
                .toList();
        var candidates = storedDecisions.stream()
                .filter(decision -> decision.evaluation().skipReason() == null)
                .map(StoredDecision::device)
                .toList();
        var historyBlocks = findHistoryBlocks(original, candidates);

        return storedDecisions.stream()
                .map(decision -> new PreparedDevice(decision.device(), evaluateDevice(decision, original,
                        historyBlocks.get(decision.device().getSerialNumber()))))
                .toList();
    }

    Map<String, String> findHistoryBlocks(BulkUpdateEntity original, List<DeviceUpdateEntity> candidates) {
        return findHistoryBlocks(original.getAccountId(), original.getSettingKey(), List.of(original.getId()), candidates);
    }

    String findDispatchHistoryBlock(DeviceUpdateEntity revertDevice) {
        var revert = revertDevice.getBulkUpdate();
        UUID originalId = revert.getRevertsBulkUpdateId();
        String serial = revertDevice.getSerialNumber();
        var original = deviceUpdates.findByBulkUpdate_IdAndBulkUpdate_AccountIdAndBulkUpdate_SettingKeyAndSerialNumber(
                originalId, revert.getAccountId(), revert.getSettingKey(), serial)
                .filter(device -> device.getState() == SUCCEEDED);
        if (original.isEmpty()) {
            return "ORIGINAL_NOT_CONFIRMED";
        }

        return findHistoryBlocks(revert.getAccountId(), revert.getSettingKey(),
                List.of(originalId, revert.getId()), List.of(original.get())).get(serial);
    }

    private Map<String, String> findHistoryBlocks(String accountId, String settingKey, List<UUID> excludedOperationIds,
                                                  List<DeviceUpdateEntity> candidates) {
        if (candidates.isEmpty()) {
            return Map.of();
        }
        var candidateSerials = candidates.stream().map(DeviceUpdateEntity::getSerialNumber).toList();
        var historyBySerial = deviceUpdates.findRevertHistory(accountId, settingKey, excludedOperationIds,
                        candidateSerials, ACTIVE_STATES)
                .stream().collect(Collectors.groupingBy(RevertHistoryRow::getSerialNumber));
        Map<String, String> blocks = new HashMap<>();
        for (var candidate : candidates) {
            String serial = candidate.getSerialNumber();
            String reason = historySkipReason(candidate.getDispatchStartedAt(), historyBySerial.getOrDefault(serial, List.of()));
            if (reason != null) {
                blocks.put(serial, reason);
            }
        }
        return blocks;
    }

    private DeviceDecision evaluateDevice(StoredDecision storedDecision, BulkUpdateEntity original, String historyReason) {
        var device = storedDecision.device();
        var candidate = storedDecision.evaluation();
        String serial = device.getSerialNumber();
        if (candidate.skipReason() != null) {
            return new DeviceDecision(serial, null, candidate.skipReason().name());
        }

        if (historyReason != null) {
            return new DeviceDecision(serial, null, historyReason);
        }

        var eligibility = deviceValidator.validateDevice(serial, original.getAccountId(), original.getSettingKey());
        if (!eligibility.eligible()) {
            return new DeviceDecision(serial, null, eligibility.rejectionReason().name());
        }

        String currentValue = gateway.reportedSettings(serial).get(original.getSettingKey());
        String settingsBlock = findSettingsBlock(currentValue, device.getReportedValue());
        return settingsBlock == null ? new DeviceDecision(serial, candidate.restoreTarget(), null)
                : new DeviceDecision(serial, null, settingsBlock);
    }

    static String findSettingsBlock(String currentValue, String expectedValue) {
        if (currentValue == null) {
            return "CURRENT_VALUE_UNKNOWN";
        }
        return currentValue.equals(expectedValue) ? null : "CONFIGURATION_CHANGED";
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

    record PreparedDevice(DeviceUpdateEntity originalDevice, DeviceDecision decision) {
    }

    public record DeviceDecision(String serialNumber, String restoreTarget, String skipReason) {
    }
}
