package com.trackunit.devicemanagementcasechn.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "device_update")
public class DeviceUpdateEntity {
    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "bulk_update_id", nullable = false)
    private BulkUpdateEntity bulkUpdate;

    @Column(name = "serial_number", nullable = false)
    private String serialNumber;

    @Column(name = "previous_value")
    private String previousValue;

    @Column(name = "requested_value")
    private String requestedValue;

    @Column(name = "reported_value")
    private String reportedValue;

    @Column(name = "command_id")
    private String commandId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private DeviceUpdateState state;

    private String reason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "dispatch_started_at")
    private Instant dispatchStartedAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "timed_out_at")
    private Instant timedOutAt;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    protected DeviceUpdateEntity() {
    }

    public DeviceUpdateEntity(UUID id, BulkUpdateEntity bulkUpdate, String serialNumber,
                              String previousValue, String requestedValue, DeviceUpdateState state,
                              String reason, Instant createdAt) {
        this.id = id;
        this.bulkUpdate = bulkUpdate;
        this.serialNumber = serialNumber;
        this.previousValue = previousValue;
        this.requestedValue = requestedValue;
        this.state = state;
        this.reason = reason;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public void markSent(String commandId, Instant sentAt) {
        this.commandId = commandId;
        this.sentAt = sentAt;
        this.updatedAt = sentAt;
        this.state = DeviceUpdateState.SENT;
    }

    public void markDispatchFailed(String reason, Instant completedAt) {
        this.reason = reason;
        this.completedAt = completedAt;
        this.updatedAt = completedAt;
        this.state = DeviceUpdateState.FAILED;
    }

    public void recordAcknowledgement(DeviceUpdateState outcome, String reportedValue, String reason,
                                      Instant acknowledgedAt, Instant completedAt) {
        this.state = outcome;
        this.reportedValue = reportedValue;
        this.reason = reason;
        this.acknowledgedAt = acknowledgedAt;
        this.completedAt = completedAt;
        this.updatedAt = completedAt;
    }

    public UUID getId() {
        return id;
    }

    public BulkUpdateEntity getBulkUpdate() {
        return bulkUpdate;
    }

    public String getSerialNumber() {
        return serialNumber;
    }

    public String getPreviousValue() {
        return previousValue;
    }

    public String getRequestedValue() {
        return requestedValue;
    }

    public String getReportedValue() {
        return reportedValue;
    }

    public String getCommandId() {
        return commandId;
    }

    public DeviceUpdateState getState() {
        return state;
    }

    public String getReason() {
        return reason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getDispatchStartedAt() {
        return dispatchStartedAt;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public Instant getTimedOutAt() {
        return timedOutAt;
    }

    public Instant getAcknowledgedAt() {
        return acknowledgedAt;
    }

    public Long getVersion() {
        return version;
    }
}
