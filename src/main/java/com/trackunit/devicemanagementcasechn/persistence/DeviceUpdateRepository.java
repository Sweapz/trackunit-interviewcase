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

    Optional<DeviceUpdateEntity> findByBulkUpdate_IdAndBulkUpdate_AccountIdAndBulkUpdate_SettingKeyAndSerialNumber(
            UUID bulkUpdateId, String accountId, String settingKey, String serialNumber);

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

    @Query("""
            select device.serialNumber as serialNumber, device.state as state, device.acknowledgedAt as acknowledgedAt
            from DeviceUpdateEntity device
            where device.bulkUpdate.accountId = :accountId
              and device.bulkUpdate.settingKey = :settingKey
              and device.bulkUpdate.id not in :excludedOperationIds
              and device.serialNumber in :serialNumbers
              and (device.state in :activeStates or device.state in (
                  com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED,
                  com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT
              ))
            """)
    List<RevertHistoryRow> findRevertHistory(
            @Param("accountId") String accountId, @Param("settingKey") String settingKey,
            @Param("excludedOperationIds") Collection<UUID> excludedOperationIds,
            @Param("serialNumbers") Collection<String> serialNumbers,
            @Param("activeStates") Collection<DeviceUpdateState> activeStates);

    interface RevertHistoryRow {
        String getSerialNumber();

        DeviceUpdateState getState();

        Instant getAcknowledgedAt();
    }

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

    @Modifying
    @Query("""
            update DeviceUpdateEntity device
               set device.state = com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT,
                   device.reason = 'ACK_TIMEOUT',
                   device.timedOutAt = :now,
                   device.completedAt = :now,
                   device.updatedAt = :now,
                   device.version = device.version + 1
             where device.state = com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT
               and device.dispatchStartedAt <= :deadline
            """)
    void timeOutSentDevices(@Param("deadline") Instant deadline, @Param("now") Instant now);

    @Modifying
    @Query("""
            update DeviceUpdateEntity device
               set device.state = :outcome,
                   device.reportedValue = :reportedValue,
                   device.reason = :reason,
                   device.acknowledgedAt = :acknowledgedAt,
                   device.completedAt = case when device.timedOutAt > :now then device.timedOutAt else :now end,
                   device.updatedAt = case when device.timedOutAt > :now then device.timedOutAt else :now end,
                   device.version = device.version + 1
             where device.commandId = :commandId
               and device.serialNumber = :serialNumber
               and device.bulkUpdate.id in (
                   select operation.id from BulkUpdateEntity operation where operation.settingKey = :settingKey
               )
               and device.state in (
                   com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SENT,
                   com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT
               )
            """)
    void acknowledgeDevice(@Param("commandId") String commandId, @Param("serialNumber") String serialNumber,
                           @Param("settingKey") String settingKey, @Param("outcome") DeviceUpdateState outcome,
                           @Param("reportedValue") String reportedValue, @Param("reason") String reason,
                           @Param("acknowledgedAt") Instant acknowledgedAt, @Param("now") Instant now);
}
