package com.trackunit.devicemanagementcasechn.graphql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.trackunit.devicecase.gateway.DeviceSimulator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bulk-update-workflow-test",
        "bulk-update.scheduling.enabled=true",
        "bulk-update.dispatch.delay=PT0.05S"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BulkUpdateWorkflowHttpTest {
    private static final String ACCOUNT_ID = "acc_nordbyg";
    private static final String SERIAL_NUMBER = "3456281";
    private static final String SETTING_KEY = "operatingMode";
    private static final String ORIGINAL_VALUE = "ALWAYS_ON";
    private static final String UPDATE_VALUE = "POWER_SAVE";

    private static final String CREATE = """
            mutation CreateBulkUpdate($input: CreateBulkUpdateInput!) {
                createBulkUpdate(input: $input) {
                    bulkUpdate { id }
                    errors { code message serialNumber }
                }
            }
            """;
    private static final String REVERT = """
            mutation RevertBulkUpdate($id: ID!) {
                revertBulkUpdate(id: $id) {
                    bulkUpdate { id reverts { id } }
                    errors { code message serialNumber }
                }
            }
            """;
    private static final String QUERY = """
            query GetBulkUpdate($id: ID!) {
                bulkUpdate(id: $id) {
                    id kind status
                    counts { total succeeded }
                    devices { serialNumber state previousValue requestedValue reportedValue }
                    reverts { id }
                    revertedBy { id }
                }
            }
            """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @TestBean(name = "deviceSimulator", methodName = "createSimulator", enforceOverride = true)
    private DeviceSimulator simulator;

    static DeviceSimulator createSimulator() {
        return DeviceSimulator.builder()
                .seed(42)
                .timeScale(0.01)
                .gatewayFailureRate(0)
                .deviceBusyRate(0)
                .build();
    }

    @AfterEach
    void closeSimulator() {
        simulator.close();
    }

    @Test
    void createsDispatchesAndRevertsThroughGraphQl() throws Exception {
        assertThat(simulator.reportedSettings(SERIAL_NUMBER)).containsEntry(SETTING_KEY, ORIGINAL_VALUE);

        var creation = execute(CREATE, Map.of("input", Map.of(
                "settingKey", SETTING_KEY, "value", UPDATE_VALUE, "serialNumbers", List.of(SERIAL_NUMBER))));
        String originalId = operationId(creation, "createBulkUpdate");
        awaitSuccess(originalId, "UPDATE", ORIGINAL_VALUE, UPDATE_VALUE);

        var revert = execute(REVERT, Map.of("id", originalId))
                .andExpect(jsonPath("$.data.revertBulkUpdate.bulkUpdate.reverts.id").value(originalId));
        String revertId = operationId(revert, "revertBulkUpdate");
        awaitSuccess(revertId, "REVERT", UPDATE_VALUE, ORIGINAL_VALUE);

        query(originalId).andExpect(jsonPath("$.data.bulkUpdate.revertedBy.id").value(revertId));
        query(revertId).andExpect(jsonPath("$.data.bulkUpdate.reverts.id").value(originalId));
        assertThat(simulator.reportedSettings(SERIAL_NUMBER)).containsEntry(SETTING_KEY, ORIGINAL_VALUE);
    }

    private void awaitSuccess(String operationId, String kind, String previousValue, String targetValue) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> query(operationId)
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data.bulkUpdate.kind").value(kind))
                .andExpect(jsonPath("$.data.bulkUpdate.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.total").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.counts.succeeded").value(1))
                .andExpect(jsonPath("$.data.bulkUpdate.devices", hasSize(1)))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[0].serialNumber").value(SERIAL_NUMBER))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[0].state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[0].previousValue").value(previousValue))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[0].requestedValue").value(targetValue))
                .andExpect(jsonPath("$.data.bulkUpdate.devices[0].reportedValue").value(targetValue)));
    }

    private String operationId(ResultActions mutation, String field) throws Exception {
        var result = mutation.andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(jsonPath("$.data." + field + ".errors", hasSize(0)))
                .andExpect(jsonPath("$.data." + field + ".bulkUpdate.id").isString())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).at("/data/" + field + "/bulkUpdate/id").asText();
    }

    private ResultActions query(String operationId) throws Exception {
        return execute(QUERY, Map.of("id", operationId));
    }

    private ResultActions execute(String document, Map<String, Object> variables) throws Exception {
        var actions = mvc.perform(post("/graphql").contentType(APPLICATION_JSON).accept(APPLICATION_JSON)
                .header("X-Account-Id", ACCOUNT_ID)
                .content(json.writeValueAsString(Map.of("query", document, "variables", variables))));
        var result = actions.andReturn();
        if (result.getRequest().isAsyncStarted()) {
            actions = mvc.perform(asyncDispatch(result));
        }
        return actions.andExpect(status().isOk());
    }
}
