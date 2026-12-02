package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DispatchWorker {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final DeviceUpdateRepository deviceUpdates;
    private final DeviceDispatchService dispatcher;
    private final PageRequest batch;

    public DispatchWorker(DeviceUpdateRepository deviceUpdates, DeviceDispatchService dispatcher,
                          @Value("${bulk-update.dispatch.batch-size:50}") int batchSize) {
        this.deviceUpdates = deviceUpdates;
        this.dispatcher = dispatcher;
        this.batch = PageRequest.ofSize(batchSize);
    }

    @Scheduled(fixedDelayString = "${bulk-update.dispatch.delay:PT1S}")
    public void runBatch() {
        for (var deviceUpdateId : deviceUpdates.findIdsByState(DeviceUpdateState.PENDING, batch)) {
            try {
                dispatcher.dispatch(deviceUpdateId);
            } catch (RuntimeException failure) {
                log.warn("Dispatch failed for device update {} ({})", deviceUpdateId, failure.getClass().getSimpleName());
            }
        }
    }
}
