package com.trackunit.devicemanagementcasechn.persistence;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

public interface DeviceUpdateRepository extends Repository<DeviceUpdateEntity, UUID> {
    <S extends DeviceUpdateEntity> List<S> saveAll(Iterable<S> devices);

    List<DeviceUpdateEntity> findAllByBulkUpdate_IdAndBulkUpdate_AccountId(UUID bulkUpdateId, String accountId);
}
