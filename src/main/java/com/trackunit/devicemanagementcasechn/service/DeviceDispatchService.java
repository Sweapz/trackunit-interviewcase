package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.AckStatus;
import com.trackunit.devicecase.gateway.DeviceAck;
import com.trackunit.devicecase.gateway.DeviceDirectory;
import com.trackunit.devicecase.gateway.DeviceGateway;
import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.GatewayUnavailableException;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;

@Service
public class DeviceDispatchService {
    private static final Logger log = LoggerFactory.getLogger(DeviceDispatchService.class);

    private final DispatchClaimService claims;
    private final DeviceUpdateRepository deviceUpdates;
    private final DeviceDirectory directory;
    private final DeviceGateway gateway;
    private final RevertEligibilityService revertEligibility;
    private final TransactionTemplate transaction;
    private final Object acknowledgementLock = new Object();

    public DeviceDispatchService(DispatchClaimService claims, DeviceUpdateRepository deviceUpdates,
                                 DeviceDirectory directory, DeviceGateway gateway,
                                 RevertEligibilityService revertEligibility,
                                 PlatformTransactionManager transactionManager) {
        this.claims = claims;
        this.deviceUpdates = deviceUpdates;
        this.directory = directory;
        this.gateway = gateway;
        this.revertEligibility = revertEligibility;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @PostConstruct
    void registerListener() {
        gateway.onAck(this::onAcknowledgement);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void dispatch(UUID deviceUpdateId) {
        if (!claims.tryClaim(deviceUpdateId)) {
            return;
        }

        var device = loadClaim(deviceUpdateId);
        var operation = device.getBulkUpdate();
        String serialNumber = device.getSerialNumber();
        Optional<DeviceInfo> directoryResult;
        try {
            directoryResult = directory.findDevice(serialNumber);
        } catch (RuntimeException failure) {
            log.warn("Directory lookup failed for device update {} ({})", deviceUpdateId, failure.getClass().getSimpleName());
            recordDispatchFailure(deviceUpdateId, "DEVICE_DIRECTORY_LOOKUP_FAILED");
            return;
        }

        boolean isRevert = operation.getRevertsBulkUpdateId() != null;
        var ownedDevice = directoryResult.filter(info -> operation.getAccountId().equals(info.accountId()));
        if (ownedDevice.isEmpty()) {
            if (isRevert) {
                recordDispatchSkip(deviceUpdateId, "DEVICE_NOT_AVAILABLE");
            } else {
                recordDispatchFailure(deviceUpdateId, "DEVICE_NOT_AVAILABLE");
            }
            return;
        }
        if (isRevert && !BulkUpdateDeviceValidator.supportsSetting(ownedDevice.get().model(), operation.getSettingKey())) {
            recordDispatchSkip(deviceUpdateId, "MODEL_NOT_SUPPORTED");
            return;
        }

        // Gateway callbacks run on separate threads and wait until the command ID is committed.
        synchronized (acknowledgementLock) {
            if (isRevert && !canSendRevert(device)) {
                return;
            }
            String commandId;
            try {
                commandId = gateway.send(serialNumber, operation.getSettingKey(), device.getRequestedValue());
            } catch (GatewayUnavailableException failure) {
                recordDispatchFailure(deviceUpdateId, "GATEWAY_UNAVAILABLE");
                return;
            } catch (IllegalArgumentException failure) {
                recordDispatchFailure(deviceUpdateId, "DEVICE_NOT_AVAILABLE");
                return;
            } catch (RuntimeException failure) {
                log.warn("Dispatch outcome is uncertain for device update {} ({})",
                        deviceUpdateId, failure.getClass().getSimpleName());
                return;
            }

            if (commandId == null || commandId.isBlank()) {
                log.warn("Gateway returned no command ID for device update {}", deviceUpdateId);
                return;
            }
            transaction.executeWithoutResult(status -> loadClaim(deviceUpdateId).markSent(commandId, Instant.now()));
        }
    }

    private boolean canSendRevert(DeviceUpdateEntity device) {
        UUID deviceUpdateId = device.getId();
        String historyBlock;
        try {
            historyBlock = revertEligibility.findDispatchHistoryBlock(device);
        } catch (DataAccessException failure) {
            log.warn("Revert history lookup failed for device update {} ({})",
                    deviceUpdateId, failure.getClass().getSimpleName());
            recordDispatchFailure(deviceUpdateId, "REVERT_HISTORY_LOOKUP_FAILED");
            return false;
        }

        if (historyBlock != null) {
            recordDispatchSkip(deviceUpdateId, historyBlock);
            return false;
        }

        String currentValue;
        try {
            currentValue = gateway.reportedSettings(device.getSerialNumber()).get(device.getBulkUpdate().getSettingKey());
        } catch (RuntimeException failure) {
            log.warn("Reported settings lookup failed for device update {} ({})",
                    deviceUpdateId, failure.getClass().getSimpleName());
            recordDispatchFailure(deviceUpdateId, "REPORTED_SETTINGS_LOOKUP_FAILED");
            return false;
        }

        String settingsBlock = RevertEligibilityService.findSettingsBlock(currentValue, device.getPreviousValue());
        if (settingsBlock != null) {
            recordDispatchSkip(deviceUpdateId, settingsBlock);
            return false;
        }
        return true;
    }

    private DeviceUpdateEntity loadClaim(UUID deviceUpdateId) {
        return deviceUpdates.findByIdAndState(deviceUpdateId, DISPATCHING).orElseThrow();
    }

    private void recordDispatchFailure(UUID deviceUpdateId, String reason) {
        transaction.executeWithoutResult(status -> loadClaim(deviceUpdateId).markDispatchFailed(reason, Instant.now()));
    }

    private void recordDispatchSkip(UUID deviceUpdateId, String reason) {
        transaction.executeWithoutResult(status -> loadClaim(deviceUpdateId).markDispatchSkipped(reason, Instant.now()));
    }

    private void onAcknowledgement(DeviceAck ack) {
        synchronized (acknowledgementLock) {
            try {
                boolean applied = ack.status() == AckStatus.APPLIED;
                transaction.executeWithoutResult(status -> deviceUpdates.acknowledgeDevice(
                        ack.commandId(), ack.serialNumber(), ack.settingKey(), applied ? SUCCEEDED : FAILED,
                        applied ? ack.reportedValue() : null, applied ? null : ack.reason(), ack.receivedAt(), Instant.now()));
            } catch (RuntimeException failure) {
                log.error("Could not persist device acknowledgement ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
