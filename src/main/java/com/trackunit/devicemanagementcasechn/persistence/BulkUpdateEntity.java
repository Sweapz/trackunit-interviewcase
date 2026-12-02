package com.trackunit.devicemanagementcasechn.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "bulk_update")
public class BulkUpdateEntity {
    @Id
    private UUID id;

    @Column(name = "account_id", nullable = false)
    private String accountId;

    @Column(name = "setting_key", nullable = false)
    private String settingKey;

    @Column(name = "requested_value")
    private String requestedValue;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "reverts_bulk_update_id")
    private UUID revertsBulkUpdateId;

    protected BulkUpdateEntity() {
    }

    public BulkUpdateEntity(UUID id, String accountId, String settingKey, String requestedValue,
                            Instant createdAt, UUID revertsBulkUpdateId) {
        this.id = id;
        this.accountId = accountId;
        this.settingKey = settingKey;
        this.requestedValue = requestedValue;
        this.createdAt = createdAt;
        this.revertsBulkUpdateId = revertsBulkUpdateId;
    }

    public UUID getId() {
        return id;
    }

    public String getAccountId() {
        return accountId;
    }

    public String getSettingKey() {
        return settingKey;
    }

    public String getRequestedValue() {
        return requestedValue;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public UUID getRevertsBulkUpdateId() {
        return revertsBulkUpdateId;
    }
}
