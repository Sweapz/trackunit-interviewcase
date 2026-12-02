package com.trackunit.devicemanagementcasechn.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class BulkUpdateRequestValidatorTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final List<String> SERIAL_NUMBERS = List.of("3456281");

    private final BulkUpdateRequestValidator validator = new BulkUpdateRequestValidator();

    @ParameterizedTest
    @ValueSource(strings = {"ALWAYS_ON", "POWER_SAVE", "DEEP_SLEEP"})
    void acceptsSupportedOperatingModes(String value) {
        var request = validator.validate(ACCOUNT_ID, "operatingMode", value, SERIAL_NUMBERS);

        assertThat(request.value()).isEqualTo(value);
    }

    @ParameterizedTest
    @CsvSource({
            "reportingIntervalSeconds, 00030, 30",
            "reportingIntervalSeconds, 3600, 3600",
            "input1OffsetHours, 000, 0",
            "input1OffsetHours, 99999, 99999"
    })
    void acceptsInclusiveBoundariesAndNormalizesIntegers(String settingKey, String value, String expected) {
        var request = validator.validate(ACCOUNT_ID, settingKey, value, SERIAL_NUMBERS);

        assertThat(request.value()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "reportingIntervalSeconds, 29",
            "reportingIntervalSeconds, 3601",
            "reportingIntervalSeconds, 30.0",
            "reportingIntervalSeconds, 2147483648",
            "input1OffsetHours, -1",
            "input1OffsetHours, 100000",
            "input1OffsetHours, abc",
            "operatingMode, power_save"
    })
    void rejectsInvalidSettingValues(String settingKey, String value) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(ACCOUNT_ID, settingKey, value, SERIAL_NUMBERS));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "unknown"})
    void rejectsUnsupportedSettingKeys(String settingKey) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(ACCOUNT_ID, settingKey, "POWER_SAVE", SERIAL_NUMBERS))
                .withMessage("Unsupported setting key");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void requiresAnAccountId(String accountId) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(accountId, "operatingMode", "POWER_SAVE", SERIAL_NUMBERS))
                .withMessage("Account ID is required");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void requiresASettingValue(String value) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(ACCOUNT_ID, "operatingMode", value, SERIAL_NUMBERS))
                .withMessage("Setting value is required");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void requiresAtLeastOneSerialNumber(List<String> serialNumbers) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(ACCOUNT_ID, "operatingMode", "POWER_SAVE", serialNumbers))
                .withMessage("At least one serial number is required");
    }

    @Test
    void rejectsNullSerialEntries() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(ACCOUNT_ID, "operatingMode", "POWER_SAVE",
                        Arrays.asList("3456281", null)))
                .withMessage("Serial numbers must not be null");
    }

    @Test
    void deduplicatesSerialsInFirstSeenOrder() {
        var request = validator.validate(ACCOUNT_ID, "operatingMode", "POWER_SAVE",
                List.of("3458520", "3456281", "3458520", "3416459", "3456281"));

        assertThat(request.accountId()).isEqualTo(ACCOUNT_ID);
        assertThat(request.settingKey()).isEqualTo("operatingMode");
        assertThat(request.serialNumbers()).containsExactly("3458520", "3456281", "3416459");
    }
}
