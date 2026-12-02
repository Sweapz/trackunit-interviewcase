package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-test",
        "bulk-update.scheduling.enabled=false"
})
class DispatchClaimServiceTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final Instant CREATED_AT = Instant.EPOCH;

    @Autowired
    private DispatchClaimService claims;

    @Autowired
    private BulkUpdateRepository bulkUpdates;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void commitsClaimAndLeavesRowUnchangedOnSecondAttempt() {
        UUID deviceUpdateId = UUID.randomUUID();
        UUID operationId = insertPendingDevice(deviceUpdateId);

        assertThat(claims.tryClaim(deviceUpdateId)).isTrue();
        var claimed = loadDevice(operationId);
        assertThat(claimed.getState()).isEqualTo(DISPATCHING);
        assertThat(claimed.getDispatchStartedAt()).isAfter(CREATED_AT);
        assertThat(claimed.getUpdatedAt()).isEqualTo(claimed.getDispatchStartedAt());
        assertThat(claimed.getVersion()).isEqualTo(1L);

        assertThat(claims.tryClaim(deviceUpdateId)).isFalse();
        var reloaded = loadDevice(operationId);
        assertThat(reloaded.getState()).isEqualTo(DISPATCHING);
        assertThat(reloaded.getDispatchStartedAt()).isEqualTo(claimed.getDispatchStartedAt());
        assertThat(reloaded.getUpdatedAt()).isEqualTo(claimed.getUpdatedAt());
        assertThat(reloaded.getVersion()).isEqualTo(claimed.getVersion());
    }

    @Test
    void onlyOneConcurrentCallerCanClaimTheSameDeviceRow() throws Exception {
        UUID deviceUpdateId = UUID.randomUUID();
        UUID operationId = insertPendingDevice(deviceUpdateId);
        var ready = new CyclicBarrier(2);
        Callable<Boolean> claim = () -> {
            ready.await(5, TimeUnit.SECONDS);
            return claims.tryClaim(deviceUpdateId);
        };

        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(claim);
            var second = executor.submit(claim);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            executor.shutdownNow();
        }

        var claimed = loadDevice(operationId);
        assertThat(claimed.getState()).isEqualTo(DISPATCHING);
        assertThat(claimed.getVersion()).isEqualTo(1L);
    }

    private UUID insertPendingDevice(UUID deviceUpdateId) {
        UUID operationId = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var operation = bulkUpdates.save(new BulkUpdateEntity(
                    operationId, ACCOUNT_ID, "operatingMode", "POWER_SAVE", CREATED_AT, null));
            deviceUpdates.saveAll(List.of(new DeviceUpdateEntity(
                    deviceUpdateId, operation, "3456281", null, "POWER_SAVE", PENDING, null, CREATED_AT)));
        });
        return operationId;
    }

    private DeviceUpdateEntity loadDevice(UUID operationId) {
        return deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID).getFirst();
    }
}
