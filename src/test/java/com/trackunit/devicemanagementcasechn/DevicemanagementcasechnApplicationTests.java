package com.trackunit.devicemanagementcasechn;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:bulk-update-test")
class DevicemanagementcasechnApplicationTests {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @Transactional
    void migratedSchemaAllowsPendingDevicesAndRejectsDuplicateSerialsWithinAnOperation() {
        UUID operationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at)
                VALUES (?, 'acc_nordbyg', 'operatingMode', 'POWER_SAVE', CURRENT_TIMESTAMP)
                """, operationId);

        insertPendingDevice(operationId, "3456281");
        insertPendingDevice(operationId, "3458520");

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM device_update WHERE bulk_update_id = ? AND command_id IS NULL
                """, Integer.class, operationId)).isEqualTo(2);
        assertThatThrownBy(() -> insertPendingDevice(operationId, "3456281"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    private void insertPendingDevice(UUID operationId, String serialNumber) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, requested_value, state, created_at, updated_at)
                VALUES (?, ?, ?, 'POWER_SAVE', 'PENDING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), operationId, serialNumber);
    }

}
