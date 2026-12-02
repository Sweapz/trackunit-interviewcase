package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.ACTIVE_STATES;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.REJECTED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SKIPPED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;

@Service
public class BulkUpdateQueryService {
    private final BulkUpdateRepository bulkUpdates;
    private final DeviceUpdateRepository deviceUpdates;

    public BulkUpdateQueryService(BulkUpdateRepository bulkUpdates, DeviceUpdateRepository deviceUpdates) {
        this.bulkUpdates = bulkUpdates;
        this.deviceUpdates = deviceUpdates;
    }

    public Optional<BulkUpdateView> find(String accountId, UUID operationId) {
        return bulkUpdates.findByIdAndAccountId(operationId, accountId).map(this::toView);
    }

    public Optional<BulkUpdateView> findRevert(String accountId, UUID originalId) {
        return bulkUpdates.findByAccountIdAndRevertsBulkUpdateId(accountId, originalId).map(this::toView);
    }

    private BulkUpdateView toView(BulkUpdateEntity operation) {
        var devices = deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operation.getId(), operation.getAccountId());
        var countsByState = new EnumMap<DeviceUpdateState, Integer>(DeviceUpdateState.class);
        for (var device : devices) {
            countsByState.merge(device.getState(), 1, Integer::sum);
        }
        var status = ACTIVE_STATES.stream().anyMatch(countsByState::containsKey)
                ? BulkUpdateStatus.IN_PROGRESS : BulkUpdateStatus.COMPLETED;
        var counts = new DeviceCounts(devices.size(), countsByState.getOrDefault(PENDING, 0),
                countsByState.getOrDefault(DISPATCHING, 0), countsByState.getOrDefault(SENT, 0),
                countsByState.getOrDefault(SUCCEEDED, 0), countsByState.getOrDefault(FAILED, 0),
                countsByState.getOrDefault(TIMED_OUT, 0), countsByState.getOrDefault(REJECTED, 0),
                countsByState.getOrDefault(SKIPPED, 0));
        var deviceViews = devices.stream()
                .sorted(Comparator.comparing(DeviceUpdateEntity::getSerialNumber))
                .map(this::toDeviceView)
                .toList();
        var kind = operation.getRevertsBulkUpdateId() == null ? BulkUpdateKind.UPDATE : BulkUpdateKind.REVERT;
        return new BulkUpdateView(operation.getId().toString(), kind, status, operation.getSettingKey(),
                operation.getRequestedValue(), operation.getCreatedAt().toString(), counts, deviceViews,
                operation.getRevertsBulkUpdateId());
    }

    private BulkUpdateDeviceView toDeviceView(DeviceUpdateEntity device) {
        String timedOutAt = device.getTimedOutAt() == null ? null : device.getTimedOutAt().toString();
        return new BulkUpdateDeviceView(device.getSerialNumber(), device.getState(), device.getRequestedValue(),
                device.getReportedValue(), device.getPreviousValue(), device.getReason(),
                device.getUpdatedAt().toString(), timedOutAt);
    }

    public record BulkUpdateView(String id, BulkUpdateKind kind, BulkUpdateStatus status, String settingKey,
                                 String value, String createdAt, DeviceCounts counts, List<BulkUpdateDeviceView> devices,
                                 UUID revertsOperationId) {
    }

    public record BulkUpdateDeviceView(String serialNumber, DeviceUpdateState state, String requestedValue,
                                       String reportedValue, String previousValue, String reason, String updatedAt,
                                       String timedOutAt) {
    }

    public record DeviceCounts(int total, int pending, int dispatching, int sent, int succeeded, int failed,
                               int timedOut, int rejected, int skipped) {
    }

    public enum BulkUpdateKind {
        UPDATE,
        REVERT
    }

    public enum BulkUpdateStatus {
        IN_PROGRESS,
        COMPLETED
    }
}
