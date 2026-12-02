package com.trackunit.devicemanagementcasechn.persistence;

import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface BulkUpdateRepository extends Repository<BulkUpdateEntity, UUID> {
    <S extends BulkUpdateEntity> S save(S operation);

    Optional<BulkUpdateEntity> findByIdAndAccountId(UUID id, String accountId);

    Optional<BulkUpdateEntity> findByAccountIdAndRevertsBulkUpdateId(String accountId, UUID originalOperationId);
}
