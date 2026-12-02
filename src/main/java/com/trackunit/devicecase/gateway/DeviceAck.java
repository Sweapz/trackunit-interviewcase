package com.trackunit.devicecase.gateway;

import java.time.Instant;

/** A device's answer to a command. Written Java 11 style; turn it into a record if you like. */
public final class DeviceAck {
    private final String commandId;
    private final String serialNumber;
    private final String settingKey;
    private final AckStatus status;
    private final String reportedValue;
    private final String reason;
    private final Instant receivedAt;

    public DeviceAck(String commandId, String serialNumber, String settingKey, AckStatus status,
                     String reportedValue, String reason, Instant receivedAt) {
        this.commandId = commandId;
        this.serialNumber = serialNumber;
        this.settingKey = settingKey;
        this.status = status;
        this.reportedValue = reportedValue;
        this.reason = reason;
        this.receivedAt = receivedAt;
    }

    public String commandId() { return commandId; }
    public String serialNumber() { return serialNumber; }
    public String settingKey() { return settingKey; }
    public AckStatus status() { return status; }
    /** The value the device reports after the command. Null when rejected. */
    public String reportedValue() { return reportedValue; }
    /** Why the device rejected the command, for example DEVICE_BUSY. Null when applied. */
    public String reason() { return reason; }
    public Instant receivedAt() { return receivedAt; }

    @Override public String toString() {
        return "DeviceAck[" + commandId + ", " + serialNumber + ", " + settingKey + ", " + status
                + ", reported=" + reportedValue + ", reason=" + reason + "]";
    }
}
