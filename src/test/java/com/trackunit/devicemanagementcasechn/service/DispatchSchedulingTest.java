package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-scheduling-test",
        "bulk-update.dispatch.delay=PT0.05S"
})
class DispatchSchedulingTest {
    @Autowired
    private BulkUpdateCreationService creation;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @MockitoBean
    private DeviceSimulator gateway;

    @Test
    void schedulesDispatchOfANewlyCommittedPendingRow() {
        String accountId = "acc_nordbyg";
        String serial = "scheduled";
        String settingKey = "operatingMode";
        String value = "POWER_SAVE";
        when(gateway.findDevice(serial)).thenReturn(Optional.of(new DeviceInfo(serial, accountId, "TU600", "1.0")));
        when(gateway.reportedSettings(serial)).thenReturn(Map.of());
        when(gateway.send(serial, settingKey, value)).thenReturn("scheduled-command");

        var operationId = creation.create(accountId, settingKey, value, List.of(serial));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, accountId))
                        .singleElement().satisfies(device -> {
                            assertThat(device.getState()).isEqualTo(SENT);
                            assertThat(device.getCommandId()).isEqualTo("scheduled-command");
                        }));
        verify(gateway).send(serial, settingKey, value);
    }
}
