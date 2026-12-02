package com.trackunit.devicemanagementcasechn.graphql;

import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService.BulkUpdateView;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.ContextValue;
import org.springframework.graphql.data.method.annotation.QueryMapping;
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
        UUID operationId;
        try {
            operationId = UUID.fromString(id);
        } catch (IllegalArgumentException invalidId) {
            return null;
        }
        if (!operationId.toString().equalsIgnoreCase(id)) {
            return null;
        }
        return queries.find(accountId, operationId).orElse(null);
    }
}
