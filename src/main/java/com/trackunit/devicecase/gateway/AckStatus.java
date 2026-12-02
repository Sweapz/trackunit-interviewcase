package com.trackunit.devicecase.gateway;

public enum AckStatus {
    /** The device applied the change. Check {@link DeviceAck#reportedValue()} for what it actually applied. */
    APPLIED,
    /** The device refused the change. See {@link DeviceAck#reason()}. */
    REJECTED
}
