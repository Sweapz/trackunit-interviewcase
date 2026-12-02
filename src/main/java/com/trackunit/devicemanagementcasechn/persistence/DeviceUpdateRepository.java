package com.trackunit.devicemanagementcasechn.persistence;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface DeviceUpdateRepository extends Repository<DeviceUpdateEntity, UUID> {
    <S extends DeviceUpdateEntity> List<S> saveAll(Iterable<S> devices);

    List<DeviceUpdateEntity> findAllByBulkUpdate_IdAndBulkUpdate_AccountId(UUID bulkUpdateId, String accountId);

    @Query("""
            select device.id from DeviceUpdateEntity device
            where device.state = :state
            order by device.createdAt, device.id
            """)
    List<UUID> findIdsByState(@Param("state") DeviceUpdateState state, Pageable page);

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

    @Modifying
    @Query("""
            update DeviceUpdateEntity device
               set device.state = com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.DISPATCHING,
                   device.dispatchStartedAt = :claimedAt,
                   device.updatedAt = :claimedAt,
                   device.version = device.version + 1
             where device.id = :id
               and device.state = com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.PENDING
            """)
    int claimPending(@Param("id") UUID id, @Param("claimedAt") Instant claimedAt);

    @EntityGraph(attributePaths = "bulkUpdate")
    Optional<DeviceUpdateEntity> findByIdAndState(UUID id, DeviceUpdateState state);

    Optional<DeviceUpdateEntity> findByCommandIdAndSerialNumberAndBulkUpdate_SettingKeyAndState(
            String commandId, String serialNumber, String settingKey, DeviceUpdateState state);
}
