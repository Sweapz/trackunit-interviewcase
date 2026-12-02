package com.trackunit.devicemanagementcasechn.service;

import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import com.trackunit.devicemanagementcasechn.service.RevertCandidateEvaluator.Evaluation;
import com.trackunit.devicemanagementcasechn.service.RevertCandidateEvaluator.SkipReason;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class RevertCandidateEvaluatorTest {
    private final RevertCandidateEvaluator evaluator = new RevertCandidateEvaluator();

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "PENDING,     POWER_SAVE, NULL,      NULL,       ORIGINAL_NOT_CONFIRMED",
            "DISPATCHING, POWER_SAVE, NULL,      NULL,       ORIGINAL_NOT_CONFIRMED",
            "SENT,        POWER_SAVE, NULL,      NULL,       ORIGINAL_NOT_CONFIRMED",
            "FAILED,      POWER_SAVE, ALWAYS_ON, NULL,       ORIGINAL_NOT_CONFIRMED",
            "REJECTED,    NULL,       NULL,      NULL,       ORIGINAL_NOT_CONFIRMED",
            "SKIPPED,     NULL,       NULL,      NULL,       ORIGINAL_NOT_CONFIRMED",
            "SUCCEEDED,   NULL,       ALWAYS_ON, NULL,       PREVIOUS_VALUE_UNKNOWN",
            "SUCCEEDED,   POWER_SAVE, NULL,      NULL,       APPLIED_VALUE_UNKNOWN",
            "SUCCEEDED,   POWER_SAVE, POWER_SAVE, NULL,      NO_CHANGE",
            "SUCCEEDED,   POWER_SAVE, ALWAYS_ON, POWER_SAVE, NULL"
    })
    void evaluatesStoredDeviceFacts(DeviceUpdateState state, String previousValue, String reportedValue,
                                    String restoreTarget, SkipReason skipReason) {
        assertThat(evaluator.evaluate(state, previousValue, reportedValue))
                .isEqualTo(new Evaluation(restoreTarget, skipReason));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "TIMED_OUT, NULL, NULL, ORIGINAL_NOT_CONFIRMED",
            "SUCCEEDED, 120, 60,   NULL"
    })
    void requiresAConfirmedOutcomeAfterTimeout(DeviceUpdateState state, String reportedValue,
                                               String restoreTarget, SkipReason skipReason) {
        assertThat(evaluator.evaluate(state, "60", reportedValue))
                .isEqualTo(new Evaluation(restoreTarget, skipReason));
    }
}
