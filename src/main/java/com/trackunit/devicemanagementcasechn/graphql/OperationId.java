package com.trackunit.devicemanagementcasechn.graphql;

import java.util.UUID;

final class OperationId {
    private OperationId() {
    }

    static UUID parseCanonical(String value) {
        try {
            UUID id = UUID.fromString(value);
            return id.toString().equalsIgnoreCase(value) ? id : null;
        } catch (IllegalArgumentException invalidId) {
            return null;
        }
    }
}
