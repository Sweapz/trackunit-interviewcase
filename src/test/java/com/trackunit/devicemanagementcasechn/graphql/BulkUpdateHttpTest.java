package com.trackunit.devicemanagementcasechn.graphql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.REJECTED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-graphql-test",
        "bulk-update.scheduling.enabled=false"
})
@AutoConfigureMockMvc
class BulkUpdateHttpTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final Instant CREATED_AT = Instant.parse("2026-01-15T10:30:00Z");
    private static final String QUERY = """
            query GetBulkUpdate($id: ID!) {
                bulkUpdate(id: $id) {
                    id kind status settingKey value createdAt
                    counts { total pending dispatching sent succeeded failed timedOut rejected skipped }
                    devices { serialNumber state requestedValue reportedValue previousValue reason updatedAt timedOutAt }
                }
            }
            """;
    private static final String CREATE = """
            mutation CreateBulkUpdate($input: CreateBulkUpdateInput!) {
                createBulkUpdate(input: $input) {
                    bulkUpdate {
                        id kind status settingKey value
                        counts { total pending rejected }
                        devices { serialNumber state previousValue requestedValue reason }
                    }
                    errors { code message serialNumber }
                }
            }
            """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void ownerSeesDeviceDetailsAndCountsForEveryState() throws Exception {
        UUID operationId = insertOperation(ACCOUNT_ID);
        for (var state : DeviceUpdateState.values()) {
            insertDevice(operationId, state);
        }

        query(operationId.toString(), ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.bulkUpdate.id").value(operationId.toString()))
                .andExpect(jsonPath("$.data.bulkUpdate.kind").value("UPDATE"))
                .andExpect(jsonPath("$.data.bulkUpdate.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.bulkUpdate.settingKey").value("operatingMode"))
                .andExpect(jsonPath("$.data.bulkUpdate.value").value("POWER_SAVE"))
                .andExpect(jsonPath("$.data.bulkUpdate.createdAt").value(CREATED_AT.toString()))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.total").value(8))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.pending").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.dispatching").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.sent").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.succeeded").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.failed").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.timedOut").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.rejected").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.skipped").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.devices", hasSize(8)))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[?(@.state == 'SUCCEEDED')].previousValue",
                        contains("ALWAYS_ON")))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[?(@.state == 'SUCCEEDED')].reportedValue",
                        contains("POWER_SAVE")))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[?(@.state == 'TIMED_OUT')].timedOutAt",
                        contains(CREATED_AT.plusSeconds(120).toString())));
    }

    @Test
    void terminalFailuresStillAllowCompletedStatus() throws Exception {
        UUID operationId = insertOperation(ACCOUNT_ID);
        insertDevice(operationId, FAILED);
        insertDevice(operationId, REJECTED);
        insertDevice(operationId, TIMED_OUT);

        query(operationId.toString(), ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.bulkUpdate.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.total").value(3))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.succeeded").value(0))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.failed").value(1));
    }

    @Test
    void missingAndForeignIdsReturnTheSameNullResult() throws Exception {
        UUID foreignId = insertOperation("acc_other");
        insertDevice(foreignId, SUCCEEDED);

        for (String id : List.of(foreignId.toString(), UUID.randomUUID().toString(), "invalid-id")) {
            query(id, ACCOUNT_ID)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.errors").doesNotExist())
                    .andExpect(jsonPath("$.data.bulkUpdate").value(nullValue()));
        }
    }

    @Test
    void acceptsCanonicalIdsButRejectsShortenedAliases() throws Exception {
        UUID operationId = UUID.fromString("01234567-89ab-4def-8123-456789abcdef");
        insertOperation(ACCOUNT_ID, operationId);

        String canonicalId = operationId.toString();
        for (String id : List.of(canonicalId, canonicalId.toUpperCase(Locale.ROOT))) {
            query(id, ACCOUNT_ID)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.errors").doesNotExist())
                    .andExpect(jsonPath("$.data.bulkUpdate.id").value(canonicalId));
        }

        query("1234567-89ab-4def-8123-456789abcdef", ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.bulkUpdate").value(nullValue()));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void missingAndBlankAccountHeadersReturnAnError(String accountId) throws Exception {
        UUID operationId = insertOperation(ACCOUNT_ID);

        query(operationId.toString(), accountId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.code").value("ACCOUNT_ID_REQUIRED"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void createsAMixedOperationThatOnlyTheOwningAccountCanPoll() throws Exception {
        var result = create(Map.of("settingKey", "operatingMode", "value", "POWER_SAVE", "serialNumbers",
                        List.of("3456281", "3456281", "3475919", "3518799", "unknown")), ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.kind").value("UPDATE"))
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.counts.total").value(4))
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.counts.pending").value(1))
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.counts.rejected").value(3))
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.devices[?(@.state == 'PENDING')].serialNumber",
                        contains("3456281")))
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate.devices[?(@.state == 'PENDING')].previousValue",
                        contains("ALWAYS_ON")))
                .andExpect(jsonPath("$.data.createBulkUpdate.errors[?(@.code == 'DEVICE_NOT_AVAILABLE')].serialNumber",
                        containsInAnyOrder("3518799", "unknown")))
                .andExpect(jsonPath("$.data.createBulkUpdate.errors[?(@.code == 'DEVICE_NOT_AVAILABLE')].message",
                        contains("Device is not available", "Device is not available")))
                .andExpect(jsonPath("$.data.createBulkUpdate.errors[?(@.code == 'MODEL_NOT_SUPPORTED')].serialNumber",
                        contains("3475919")))
                .andReturn();

        String id = json.readTree(result.getResponse().getContentAsString())
                .at("/data/createBulkUpdate/bulkUpdate/id").asText();
        query(id, ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.bulkUpdate.id").value(id))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.total").value(4));
        query(id, "acc_alpenrent")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.bulkUpdate").value(nullValue()));
    }

    @ParameterizedTest
    @MethodSource("invalidCreationRequests")
    void invalidCreationRequestReturnsAPayloadErrorAndWritesNothing(Map<String, Object> input, String code)
            throws Exception {
        int existingOperations = countOperations();

        create(input, ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.createBulkUpdate.bulkUpdate").value(nullValue()))
                .andExpect(jsonPath("$.data.createBulkUpdate.errors", hasSize(1)))
                .andExpect(jsonPath("$.data.createBulkUpdate.errors[0].code").value(code))
                .andExpect(jsonPath("$.data.createBulkUpdate.errors[0].serialNumber").value(nullValue()));

        assertThat(countOperations()).isEqualTo(existingOperations);
    }

    private static Stream<Arguments> invalidCreationRequests() {
        var serials = List.of("3456281");
        return Stream.of(
                Arguments.of(Map.of("settingKey", "unknown", "value", "POWER_SAVE", "serialNumbers", serials),
                        "INVALID_SETTING_KEY"),
                Arguments.of(Map.of("value", "POWER_SAVE", "serialNumbers", serials), "INVALID_SETTING_KEY"),
                Arguments.of(Map.of("settingKey", "reportingIntervalSeconds", "value", "29", "serialNumbers", serials),
                        "INVALID_SETTING_VALUE"),
                Arguments.of(Map.of("settingKey", "operatingMode", "serialNumbers", serials), "INVALID_SETTING_VALUE"),
                Arguments.of(Map.of("settingKey", "operatingMode", "value", "POWER_SAVE", "serialNumbers", List.of()),
                        "SERIAL_NUMBERS_REQUIRED"),
                Arguments.of(Map.of("settingKey", "operatingMode", "value", "POWER_SAVE"), "SERIAL_NUMBERS_REQUIRED"));
    }

    @Test
    void creationRequiresAnAccountHeader() throws Exception {
        int existingOperations = countOperations();

        create(Map.of("settingKey", "operatingMode", "value", "POWER_SAVE", "serialNumbers", List.of("3456281")), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.code").value("ACCOUNT_ID_REQUIRED"))
                .andExpect(jsonPath("$.data").doesNotExist());

        assertThat(countOperations()).isEqualTo(existingOperations);
    }

    @Test
    void creationInputCannotOverrideTheAccountHeader() throws Exception {
        int existingOperations = countOperations();

        create(Map.of("settingKey", "operatingMode", "value", "POWER_SAVE", "serialNumbers", List.of("3456281"),
                        "accountId", "acc_alpenrent"), ACCOUNT_ID)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors").isNotEmpty())
                .andExpect(jsonPath("$.data.createBulkUpdate").doesNotExist());

        assertThat(countOperations()).isEqualTo(existingOperations);
    }

    private int countOperations() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM bulk_update", Integer.class);
    }

    private ResultActions create(Map<String, Object> input, String accountId) throws Exception {
        return execute(CREATE, Map.of("input", input), accountId);
    }

    private ResultActions query(String id, String accountId) throws Exception {
        return execute(QUERY, Map.of("id", id), accountId);
    }

    private ResultActions execute(String document, Map<String, Object> variables, String accountId) throws Exception {
        var request = post("/graphql").contentType(APPLICATION_JSON).accept(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("query", document, "variables", variables)));
        if (accountId != null) {
            request.header("X-Account-Id", accountId);
        }
        var actions = mvc.perform(request);
        var result = actions.andReturn();
        return result.getRequest().isAsyncStarted() ? mvc.perform(asyncDispatch(result)) : actions;
    }

    private UUID insertOperation(String accountId) {
        return insertOperation(accountId, UUID.randomUUID());
    }

    private UUID insertOperation(String accountId, UUID operationId) {
        jdbc.update("""
                INSERT INTO bulk_update (id, account_id, setting_key, requested_value, created_at)
                VALUES (?, ?, 'operatingMode', 'POWER_SAVE', ?)
                """, operationId, accountId, CREATED_AT);
        return operationId;
    }

    private void insertDevice(UUID operationId, DeviceUpdateState state) {
        jdbc.update("""
                INSERT INTO device_update (id, bulk_update_id, serial_number, previous_value, requested_value,
                    reported_value, state, created_at, updated_at, timed_out_at)
                VALUES (?, ?, ?, 'ALWAYS_ON', 'POWER_SAVE', ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), operationId, "device-" + state.name().toLowerCase(Locale.ROOT),
                state == SUCCEEDED ? "POWER_SAVE" : null, state.name(), CREATED_AT, CREATED_AT,
                state == TIMED_OUT ? CREATED_AT.plusSeconds(120) : null);
    }
}
