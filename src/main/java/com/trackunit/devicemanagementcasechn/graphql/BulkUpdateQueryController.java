package com.trackunit.devicemanagementcasechn.graphql;

import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService.BulkUpdateView;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.ContextValue;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.stereotype.Controller;

import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.graphql.AccountIdInterceptor.ACCOUNT_ID_CONTEXT_KEY;

@Controller
public class BulkUpdateQueryController {
    private final BulkUpdateQueryService queries;

    public BulkUpdateQueryController(BulkUpdateQueryService queries) {
        this.queries = queries;
    }

    @QueryMapping
    public BulkUpdateView bulkUpdate(@Argument("id") String id,
                                     @ContextValue(ACCOUNT_ID_CONTEXT_KEY) String accountId) {
        UUID operationId = OperationId.parseCanonical(id);
        return operationId == null ? null : queries.find(accountId, operationId).orElse(null);
    }

    @SchemaMapping(typeName = "BulkUpdate")
    public BulkUpdateView reverts(BulkUpdateView source, @ContextValue(ACCOUNT_ID_CONTEXT_KEY) String accountId) {
        UUID originalId = source.revertsOperationId();
        return originalId == null ? null : queries.find(accountId, originalId).orElse(null);
    }

    @SchemaMapping(typeName = "BulkUpdate")
    public BulkUpdateView revertedBy(BulkUpdateView source, @ContextValue(ACCOUNT_ID_CONTEXT_KEY) String accountId) {
        return source.revertsOperationId() == null
                ? queries.findRevert(accountId, UUID.fromString(source.id())).orElse(null) : null;
    }
}
