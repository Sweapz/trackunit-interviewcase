package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateSnapshotService.DeviceSnapshot;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.ACTIVE_STATES;

@Service
public class BulkUpdateCreationService {
    private static final String CONFLICTING_ACTIVE_UPDATE = "CONFLICTING_ACTIVE_UPDATE";

    private final BulkUpdateRequestValidator requestValidator;
    private final BulkUpdateSnapshotService snapshotService;
    private final BulkUpdateRepository bulkUpdates;
    private final DeviceUpdateRepository deviceUpdates;
    private final BulkUpdateWriteTransaction writes;

    public BulkUpdateCreationService(BulkUpdateRequestValidator requestValidator,
                                     BulkUpdateSnapshotService snapshotService,
                                     BulkUpdateRepository bulkUpdates, DeviceUpdateRepository deviceUpdates,
                                     BulkUpdateWriteTransaction writes) {
        this.requestValidator = requestValidator;
        this.snapshotService = snapshotService;
        this.bulkUpdates = bulkUpdates;
        this.deviceUpdates = deviceUpdates;
        this.writes = writes;
    }

    public UUID create(String accountId, String settingKey, String value, List<String> serialNumbers) {
        var request = requestValidator.validate(accountId, settingKey, value, serialNumbers);
        var snapshots = snapshotService.capture(request);
        return writes.execute(() -> persist(request, snapshots));
    }

    private UUID persist(NormalizedBulkUpdateRequest request, List<DeviceSnapshot> snapshots) {
        Set<String> conflictingSerials = findConflictingSerials(request, snapshots);
        Instant createdAt = Instant.now();
        UUID operationId = UUID.randomUUID();
        var operation = bulkUpdates.save(new BulkUpdateEntity(operationId, request.accountId(),
                request.settingKey(), request.value(), createdAt, null));
        var devices = snapshots.stream()
                .map(snapshot -> createDeviceRow(operation, snapshot, conflictingSerials))
                .toList();
        deviceUpdates.saveAll(devices);
        return operationId;
    }

    private Set<String> findConflictingSerials(NormalizedBulkUpdateRequest request, List<DeviceSnapshot> snapshots) {
        var eligibleSerials = snapshots.stream()
                .filter(snapshot -> snapshot.rejectionReason() == null)
                .map(DeviceSnapshot::serialNumber)
                .toList();
        if (eligibleSerials.isEmpty()) {
            return Set.of();
        }
        return deviceUpdates.findSerialNumbersByAccountAndSettingAndStates(
                request.accountId(), request.settingKey(), eligibleSerials, ACTIVE_STATES);
    }

    private DeviceUpdateEntity createDeviceRow(BulkUpdateEntity operation, DeviceSnapshot snapshot,
                                               Set<String> conflictingSerials) {
        String reason = rejectionReason(snapshot, conflictingSerials);
        boolean accepted = reason == null;
        return new DeviceUpdateEntity(UUID.randomUUID(), operation, snapshot.serialNumber(),
                accepted ? snapshot.previousValue() : null, operation.getRequestedValue(),
                accepted ? DeviceUpdateState.PENDING : DeviceUpdateState.REJECTED, reason, operation.getCreatedAt());
    }

    private String rejectionReason(DeviceSnapshot snapshot, Set<String> conflictingSerials) {
        if (snapshot.rejectionReason() != null) {
            return snapshot.rejectionReason().name();
        }
        return conflictingSerials.contains(snapshot.serialNumber()) ? CONFLICTING_ACTIVE_UPDATE : null;
    }
}
