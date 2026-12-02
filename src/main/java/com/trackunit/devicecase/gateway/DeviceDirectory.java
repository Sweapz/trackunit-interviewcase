package com.trackunit.devicecase.gateway;

import java.util.List;
import java.util.Optional;

/** Read-only lookup of device metadata, as owned by another team's service. */
public interface DeviceDirectory {

    Optional<DeviceInfo> findDevice(String serialNumber);

    List<DeviceInfo> listDevices(String accountId);
}
