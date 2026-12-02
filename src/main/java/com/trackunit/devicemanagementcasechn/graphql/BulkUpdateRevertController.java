package com.trackunit.devicemanagementcasechn.graphql;

import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService.BulkUpdateView;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateRevertService;
import com.trackunit.devicemanagementcasechn.service.RevertRequestException;
import com.trackunit.devicemanagementcasechn.service.RevertRequestException.Code;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.ContextValue;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.stereotype.Controller;

import java.util.List;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.graphql.AccountIdInterceptor.ACCOUNT_ID_CONTEXT_KEY;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SKIPPED;
import static com.trackunit.devicemanagementcasechn.service.RevertRequestException.Code.BULK_UPDATE_NOT_FOUND;

@Controller
public class BulkUpdateRevertController {
    private final BulkUpdateRevertService reverts;
    private final BulkUpdateQueryService queries;

    public BulkUpdateRevertController(BulkUpdateRevertService reverts, BulkUpdateQueryService queries) {
        this.reverts = reverts;
        this.queries = queries;
    }

    @MutationMapping
    public RevertBulkUpdatePayload revertBulkUpdate(@Argument("id") String id,
                                                    @ContextValue(ACCOUNT_ID_CONTEXT_KEY) String accountId) {
        UUID originalId = OperationId.parseCanonical(id);
        if (originalId == null) {
            return failure(BULK_UPDATE_NOT_FOUND);
        }

        UUID revertId;
        try {
            revertId = reverts.revert(accountId, originalId);
        } catch (RevertRequestException invalidRequest) {
            return failure(invalidRequest.getCode());
        }

        var operation = queries.find(accountId, revertId).orElseThrow();
        var errors = operation.devices().stream()
                .filter(device -> device.state() == SKIPPED)
                .map(UserError::forDevice)
                .toList();
        return new RevertBulkUpdatePayload(operation, errors);
    }

    private RevertBulkUpdatePayload failure(Code code) {
        return new RevertBulkUpdatePayload(null, List.of(new UserError(code.name(), code.getMessage(), null)));
    }

    public record RevertBulkUpdatePayload(BulkUpdateView bulkUpdate, List<UserError> errors) {
    }
}
