package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

@Component
public class DispatchTimeoutSweep {
    private final DeviceUpdateRepository deviceUpdates;
    private final Duration timeout;

    public DispatchTimeoutSweep(DeviceUpdateRepository deviceUpdates,
                                @Value("${bulk-update.dispatch.timeout:PT2M}") Duration timeout) {
        this.deviceUpdates = deviceUpdates;
        this.timeout = timeout;
    }

    @Scheduled(fixedDelayString = "${bulk-update.dispatch.timeout-sweep-delay:PT1S}")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void sweep() {
        Instant now = Instant.now();
        deviceUpdates.timeOutSentDevices(now.minus(timeout), now);
    }
}
