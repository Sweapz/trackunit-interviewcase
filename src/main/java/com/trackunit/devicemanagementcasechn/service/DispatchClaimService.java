package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class DispatchClaimService {
    private final DeviceUpdateRepository deviceUpdates;

    public DispatchClaimService(DeviceUpdateRepository deviceUpdates) {
        this.deviceUpdates = deviceUpdates;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean tryClaim(UUID deviceUpdateId) {
        return deviceUpdates.claimPending(deviceUpdateId, Instant.now()) == 1;
    }
}
