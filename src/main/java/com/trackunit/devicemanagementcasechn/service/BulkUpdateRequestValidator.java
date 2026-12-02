package com.trackunit.devicemanagementcasechn.service;

import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
public class BulkUpdateRequestValidator {
    private static final Set<String> OPERATING_MODES = Set.of("ALWAYS_ON", "POWER_SAVE", "DEEP_SLEEP");

    public NormalizedBulkUpdateRequest validate(String accountId, String settingKey, String value,
                                                List<String> serialNumbers) {
        if (accountId == null || accountId.isBlank()) {
            throw new IllegalArgumentException("Account ID is required");
        }
        if (serialNumbers == null || serialNumbers.isEmpty()) {
            throw new IllegalArgumentException("At least one serial number is required");
        }
        if (serialNumbers.stream().anyMatch(serial -> serial == null)) {
            throw new IllegalArgumentException("Serial numbers must not be null");
        }
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Setting value is required");
        }

        String normalizedValue = switch (settingKey) {
            case "operatingMode" -> validateOperatingMode(value);
            case "reportingIntervalSeconds" -> normalizeInteger(settingKey, value, 30, 3600);
            case "input1OffsetHours" -> normalizeInteger(settingKey, value, 0, 99999);
            case null, default -> throw new IllegalArgumentException("Unsupported setting key");
        };

        var distinctSerialNumbers = new LinkedHashSet<>(serialNumbers);
        return new NormalizedBulkUpdateRequest(accountId, settingKey, normalizedValue,
                List.copyOf(distinctSerialNumbers));
    }

    private String validateOperatingMode(String value) {
        if (!OPERATING_MODES.contains(value)) {
            throw new IllegalArgumentException("Unsupported operatingMode value");
        }
        return value;
    }

    private String normalizeInteger(String settingKey, String value, int minimum, int maximum) {
        int parsedValue;
        try {
            parsedValue = Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(settingKey + " must be an integer between " + minimum + " and " + maximum,
                    exception);
        }

        if (parsedValue < minimum || parsedValue > maximum) {
            throw new IllegalArgumentException(settingKey + " must be between " + minimum + " and " + maximum);
        }
        return Integer.toString(parsedValue);
    }
}
