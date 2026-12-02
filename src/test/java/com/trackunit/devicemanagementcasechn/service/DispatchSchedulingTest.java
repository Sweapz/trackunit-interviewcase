package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicecase.gateway.DeviceInfo;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-scheduling-test",
        "bulk-update.dispatch.delay=PT0.05S",
        "bulk-update.dispatch.timeout-sweep-delay=PT0.05S"
})
class DispatchSchedulingTest {
    @Autowired
    private BulkUpdateCreationService creation;

    @Autowired
    private DeviceUpdateRepository deviceUpdates;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private DeviceSimulator gateway;

    @Test
    void schedulesDispatchAndTimesOutAnOverdueRow() {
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

        jdbc.update("UPDATE device_update SET dispatch_started_at = ? WHERE bulk_update_id = ?",
                Instant.EPOCH, operationId);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(deviceUpdates.findAllByBulkUpdate_IdAndBulkUpdate_AccountId(operationId, accountId))
                        .singleElement().satisfies(device -> {
                            assertThat(device.getState()).isEqualTo(TIMED_OUT);
                            assertThat(device.getTimedOutAt()).isNotNull();
                        }));
    }
}
