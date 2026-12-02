package com.trackunit.devicemanagementcasechn;

import com.trackunit.devicemanagementcasechn.persistence.BulkUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateEntity;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:bulk-update-test")
class DevicemanagementcasechnApplicationTests {

    @Autowired
    private JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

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

    @Test
    @Transactional
    void roundTripsOperationAndPendingDeviceThroughJpa() {
        UUID operationId = UUID.randomUUID();
        UUID deviceUpdateId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-01-15T10:30:00.123456Z");
        var operation = new BulkUpdateEntity(
                operationId, "acc_nordbyg", "operatingMode", "POWER_SAVE", createdAt, null);
        var device = new DeviceUpdateEntity(
                deviceUpdateId, operation, "3456281", null, "POWER_SAVE", DeviceUpdateState.PENDING, null, createdAt);

        entityManager.persist(operation);
        entityManager.persist(device);
        entityManager.flush();
        entityManager.clear();

        var persistedDevice = entityManager.find(DeviceUpdateEntity.class, deviceUpdateId);
        assertThat(entityManager.getEntityManagerFactory().getPersistenceUnitUtil()
                .isLoaded(persistedDevice, "bulkUpdate")).isFalse();
        var persistedOperation = persistedDevice.getBulkUpdate();

        assertThat(persistedOperation.getId()).isEqualTo(operationId);
        assertThat(persistedOperation.getAccountId()).isEqualTo("acc_nordbyg");
        assertThat(persistedOperation.getSettingKey()).isEqualTo("operatingMode");
        assertThat(persistedOperation.getRequestedValue()).isEqualTo("POWER_SAVE");
        assertThat(persistedOperation.getCreatedAt()).isEqualTo(createdAt);
        assertThat(persistedOperation.getRevertsBulkUpdateId()).isNull();

        assertThat(persistedDevice.getSerialNumber()).isEqualTo("3456281");
        assertThat(persistedDevice.getState()).isEqualTo(DeviceUpdateState.PENDING);
        assertThat(persistedDevice.getRequestedValue()).isEqualTo("POWER_SAVE");
        assertThat(persistedDevice.getPreviousValue()).isNull();
        assertThat(persistedDevice.getCommandId()).isNull();
        assertThat(persistedDevice.getReportedValue()).isNull();
        assertThat(persistedDevice.getCreatedAt()).isEqualTo(createdAt);
        assertThat(persistedDevice.getUpdatedAt()).isEqualTo(createdAt);
        assertThat(persistedDevice.getVersion()).isZero();
        assertThat(jdbc.queryForObject("SELECT state FROM device_update WHERE id = ?", String.class, deviceUpdateId))
                .isEqualTo("PENDING");
    }

    private void insertPendingDevice(UUID operationId, String serialNumber) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, requested_value, state, created_at, updated_at)
                VALUES (?, ?, ?, 'POWER_SAVE', 'PENDING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), operationId, serialNumber);
    }

}
