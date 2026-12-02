package com.trackunit.devicemanagementcasechn.persistence;

import java.util.Set;

public enum DeviceUpdateState {
    PENDING,
    DISPATCHING,
    SENT,
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
    REJECTED,
    SKIPPED;

    public static final Set<DeviceUpdateState> ACTIVE_STATES = Set.of(PENDING, DISPATCHING, SENT);
}
