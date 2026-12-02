package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-worker-test",
        "bulk-update.scheduling.enabled=false",
        "bulk-update.dispatch.batch-size=3"
})
class DispatchWorkerTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String SETTING_KEY = "operatingMode";
    private static final String VALUE = "POWER_SAVE";

    @Autowired
    private DispatchWorker worker;

    @Autowired
    private BulkUpdateRepository bulkUpdates;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private DeviceSimulator gateway;

    @Test
    void processesOnlyTheOldestBatchAndContinuesAfterADirectoryFailure() {
        var operationId = UUID.randomUUID();
        Instant oldest = Instant.parse("2026-01-15T10:30:00Z");
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var operation = bulkUpdates.save(new BulkUpdateEntity(operationId, ACCOUNT_ID, SETTING_KEY,
                    VALUE, oldest, null));
            deviceUpdates.saveAll(List.of(
                    device(5, operation, "tied-but-outside-batch", PENDING, oldest),
                    device(4, operation, "third", PENDING, oldest),
                    device(1, operation, "newer", PENDING, oldest.plusSeconds(1)),
                    device(3, operation, "directory-error", PENDING, oldest),
                    device(2, operation, "first", PENDING, oldest),
                    device(6, operation, "already-claimed", DISPATCHING, oldest.minusSeconds(1))));
        });
        givenSendSucceeds("first");
        when(gateway.findDevice("directory-error")).thenThrow(new IllegalStateException("Directory unavailable"));
        givenSendSucceeds("third");

        worker.runBatch();

        var calls = inOrder(gateway);
        calls.verify(gateway).send("first", SETTING_KEY, VALUE);
        calls.verify(gateway).findDevice("directory-error");
        calls.verify(gateway).send("third", SETTING_KEY, VALUE);
        verify(gateway, never()).send(eq("directory-error"), anyString(), anyString());
        assertThat(deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, ACCOUNT_ID))
                .extracting(DeviceUpdateEntity::getSerialNumber, DeviceUpdateEntity::getState,
                        DeviceUpdateEntity::getReason)
                .containsExactlyInAnyOrder(
                        tuple("first", SENT, null),
                        tuple("directory-error", FAILED, "DEVICE_DIRECTORY_LOOKUP_FAILED"),
                        tuple("third", SENT, null),
                        tuple("tied-but-outside-batch", PENDING, null),
                        tuple("newer", PENDING, null),
                        tuple("already-claimed", DISPATCHING, null));
    }

    private DeviceUpdateEntity device(long id, BulkUpdateEntity operation, String serial, DeviceUpdateState state,
                                      Instant createdAt) {
        return new DeviceUpdateEntity(new UUID(0, id), operation, serial, null, VALUE, state, null, createdAt);
    }

    private void givenSendSucceeds(String serial) {
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, ACCOUNT_ID, "TU600", "1.0")));
        when(gateway.send(serial, SETTING_KEY, VALUE)).thenReturn("command-" + serial);
    }
}
