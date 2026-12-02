package com.trackunit.devicemanagementcasechn.persistence;

public enum DeviceUpdateState {
    PENDING,
    DISPATCHING,
    SENT,
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
    REJECTED,
    SKIPPED
}
