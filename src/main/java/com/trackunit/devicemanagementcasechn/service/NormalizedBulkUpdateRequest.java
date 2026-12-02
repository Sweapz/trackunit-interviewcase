package com.trackunit.devicemanagementcasechn.service;

import java.util.List;

public record NormalizedBulkUpdateRequest(
        String accountId, String settingKey, String value, List<String> serialNumbers) {

    public NormalizedBulkUpdateRequest {
        serialNumbers = List.copyOf(serialNumbers);
    }
}
