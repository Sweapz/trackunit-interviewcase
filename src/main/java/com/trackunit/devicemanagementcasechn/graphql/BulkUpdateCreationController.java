package com.trackunit.devicemanagementcasechn.graphql;

import com.trackunit.devicemanagementcasechn.service.BulkUpdateCreationService;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService.BulkUpdateDeviceView;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateQueryService.BulkUpdateView;
import com.trackunit.devicemanagementcasechn.service.BulkUpdateRequestValidationException;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.ContextValue;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.stereotype.Controller;

import java.util.List;
import java.util.UUID;

import static com.trackunit.devicemanagementcasechn.graphql.AccountIdInterceptor.ACCOUNT_ID_CONTEXT_KEY;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.REJECTED;

@Controller
public class BulkUpdateCreationController {
    private final BulkUpdateCreationService creation;
    private final BulkUpdateQueryService queries;

    public BulkUpdateCreationController(BulkUpdateCreationService creation, BulkUpdateQueryService queries) {
        this.creation = creation;
        this.queries = queries;
    }

    @MutationMapping
    public CreateBulkUpdatePayload createBulkUpdate(@Argument("input") CreateBulkUpdateInput input,
                                                    @ContextValue(ACCOUNT_ID_CONTEXT_KEY) String accountId) {
        UUID operationId;
        try {
            operationId = creation.create(accountId, input.settingKey(), input.value(), input.serialNumbers());
        } catch (BulkUpdateRequestValidationException failure) {
            return new CreateBulkUpdatePayload(null,
                    List.of(new UserError(failure.getCode().name(), failure.getMessage(), null)));
        }

        var operation = queries.find(accountId, operationId).orElseThrow();
        var errors = operation.devices().stream()
                .filter(device -> device.state() == REJECTED)
                .map(this::toDeviceError)
                .toList();
        return new CreateBulkUpdatePayload(operation, errors);
    }

    private UserError toDeviceError(BulkUpdateDeviceView device) {
        String message = switch (device.reason()) {
            case "DEVICE_NOT_AVAILABLE" -> "Device is not available";
            case "MODEL_NOT_SUPPORTED" -> "Device model does not support this setting";
            case "CONFLICTING_ACTIVE_UPDATE" -> "Device already has an active update for this setting";
            default -> "Device update was rejected";
        };
        return new UserError(device.reason(), message, device.serialNumber());
    }

    public record CreateBulkUpdateInput(String settingKey, String value, List<String> serialNumbers) {
    }

    public record CreateBulkUpdatePayload(BulkUpdateView bulkUpdate, List<UserError> errors) {
    }
}
