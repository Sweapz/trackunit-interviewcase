package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.service.RevertEligibilityService.PreparedDevice;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SKIPPED;

@Service
public class BulkUpdateRevertService {
    private final RevertEligibilityService eligibility;
    private final BulkUpdateRepository bulkUpdates;
    private final DeviceUpdateRepository deviceUpdates;
    private final BulkUpdateWriteTransaction writes;

    public BulkUpdateRevertService(RevertEligibilityService eligibility, BulkUpdateRepository bulkUpdates,
                                   DeviceUpdateRepository deviceUpdates, BulkUpdateWriteTransaction writes) {
        this.eligibility = eligibility;
        this.bulkUpdates = bulkUpdates;
        this.deviceUpdates = deviceUpdates;
        this.writes = writes;
    }

    public UUID revert(String accountId, UUID operationId) {
        var original = eligibility.requireOriginal(accountId, operationId);
        var existingRevert = findExistingRevert(original);
        if (existingRevert.isPresent()) {
            return existingRevert.get();
        }

        var prepared = eligibility.prepare(original);
        try {
            return writes.execute(() -> findExistingRevert(original).orElseGet(() -> persist(original, prepared)));
        } catch (DataIntegrityViolationException failure) {
            // A competing insert may have won the unique revert link. Look it up after rollback.
            return findExistingRevert(original).orElseThrow(() -> failure);
        }
    }

    private Optional<UUID> findExistingRevert(BulkUpdateEntity original) {
        return bulkUpdates.findByAccountIdAndRevertsBulkUpdateId(original.getAccountId(), original.getId())
                .map(BulkUpdateEntity::getId);
    }

    private UUID persist(BulkUpdateEntity original, List<PreparedDevice> prepared) {
        var candidates = prepared.stream()
                .filter(device -> device.decision().skipReason() == null)
                .map(PreparedDevice::originalDevice)
                .toList();
        var blocks = eligibility.findHistoryBlocks(original, candidates);
        var revert = bulkUpdates.save(new BulkUpdateEntity(UUID.randomUUID(), original.getAccountId(),
                original.getSettingKey(), null, Instant.now(), original.getId()));
        deviceUpdates.saveAll(prepared.stream().map(device -> createDeviceRow(revert, device, blocks)).toList());
        return revert.getId();
    }

    private DeviceUpdateEntity createDeviceRow(BulkUpdateEntity revert, PreparedDevice prepared, Map<String, String> blocks) {
        var decision = prepared.decision();
        String reason = decision.skipReason() != null ? decision.skipReason() : blocks.get(decision.serialNumber());
        boolean accepted = reason == null;
        return new DeviceUpdateEntity(UUID.randomUUID(), revert, decision.serialNumber(),
                accepted ? prepared.originalDevice().getReportedValue() : null,
                accepted ? decision.restoreTarget() : null, accepted ? PENDING : SKIPPED, reason, revert.getCreatedAt());
    }
}
