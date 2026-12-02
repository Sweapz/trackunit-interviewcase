package com.trackunit.devicemanagementcasechn.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

@Component
class BulkUpdateWriteTransaction {
    private final TransactionTemplate transaction;
    private final Object creationLock = new Object();

    BulkUpdateWriteTransaction(PlatformTransactionManager transactionManager) {
        transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    <T> T execute(Supplier<T> write) {
        synchronized (creationLock) {
            // Hold the shared creation lock through commit or rollback.
            return transaction.execute(status -> write.get());
        }
    }
}
