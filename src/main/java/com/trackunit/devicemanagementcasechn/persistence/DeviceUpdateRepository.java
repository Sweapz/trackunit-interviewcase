package com.trackunit.devicemanagementcasechn.persistence;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface DeviceUpdateRepository extends Repository<DeviceUpdateEntity, UUID> {
    <S extends DeviceUpdateEntity> List<S> saveAll(Iterable<S> devices);

    List<DeviceUpdateEntity> findAllByBulkUpdate_IdAndBulkUpdate_AccountId(UUID bulkUpdateId, String accountId);

    @Query("""
            select distinct device.serialNumber from DeviceUpdateEntity device
            where device.bulkUpdate.accountId = :accountId
              and device.bulkUpdate.settingKey = :settingKey
              and device.serialNumber in :serialNumbers
              and device.state in :states
            """)
    Set<String> findSerialNumbersByAccountAndSettingAndStates(
            @Param("accountId") String accountId, @Param("settingKey") String settingKey,
            @Param("serialNumbers") Collection<String> serialNumbers,
            @Param("states") Collection<DeviceUpdateState> states);
}
