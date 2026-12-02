package com.trackunit.devicemanagementcasechn.graphql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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

import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.FAILED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.REJECTED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.SUCCEEDED;
import static com.trackunit.devicemanagementcasechn.persistence.DeviceUpdateState.TIMED_OUT;
import static org.hamcrest.Matchers.contains;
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
class BulkUpdateQueryHttpTest {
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

    private ResultActions query(String id, String accountId) throws Exception {
        var request = post("/graphql").contentType(APPLICATION_JSON).accept(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("query", QUERY, "variables", Map.of("id", id))));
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
