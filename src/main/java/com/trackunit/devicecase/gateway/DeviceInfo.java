package com.trackunit.devicecase.gateway;

import java.util.Objects;

/** Device metadata. Written Java 11 style so it drops into any project; turn it into a record if you like. */
public final class DeviceInfo {
    private final String serialNumber;
    private final String accountId;
    private final String model;
    private final String firmwareVersion;

    public DeviceInfo(String serialNumber, String accountId, String model, String firmwareVersion) {
        this.serialNumber = serialNumber;
        this.accountId = accountId;
        this.model = model;
        this.firmwareVersion = firmwareVersion;
    }

    public String serialNumber() { return serialNumber; }
    public String accountId() { return accountId; }
    /** TU600, TU700 or GW200 */
    public String model() { return model; }
    public String firmwareVersion() { return firmwareVersion; }

    @Override public boolean equals(Object o) {
        return o instanceof DeviceInfo && ((DeviceInfo) o).serialNumber.equals(serialNumber);
    }
    @Override public int hashCode() { return Objects.hash(serialNumber); }
    @Override public String toString() {
        return "DeviceInfo[" + serialNumber + ", " + accountId + ", " + model + ", " + firmwareVersion + "]";
    }
}
