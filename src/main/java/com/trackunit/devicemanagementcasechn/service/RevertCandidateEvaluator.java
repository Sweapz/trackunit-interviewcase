package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.springframework.stereotype.Component;

@Component
public class RevertCandidateEvaluator {
    public Evaluation evaluate(DeviceUpdateState state, String previousValue, String reportedValue) {
        if (state != DeviceUpdateState.SUCCEEDED) {
            return new Evaluation(null, SkipReason.ORIGINAL_NOT_CONFIRMED);
        }
        if (previousValue == null) {
            return new Evaluation(null, SkipReason.PREVIOUS_VALUE_UNKNOWN);
        }
        if (reportedValue == null) {
            return new Evaluation(null, SkipReason.APPLIED_VALUE_UNKNOWN);
        }
        if (previousValue.equals(reportedValue)) {
            return new Evaluation(null, SkipReason.NO_CHANGE);
        }

        return new Evaluation(previousValue, null);
    }

    public record Evaluation(String restoreTarget, SkipReason skipReason) {
    }

    public enum SkipReason {
        ORIGINAL_NOT_CONFIRMED,
        PREVIOUS_VALUE_UNKNOWN,
        APPLIED_VALUE_UNKNOWN,
        NO_CHANGE
    }
}
