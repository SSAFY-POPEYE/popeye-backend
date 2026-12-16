package com.popeye.backend.popup;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Swagger is part of API-17's externally reviewable contract. Refs #72. */
@SpringBootTest(properties = "spring.autoconfigure.exclude=" + PopupCreateContractSupport.EXCLUDE_DB)
@AutoConfigureMockMvc
class HostPopupDetailOpenApiTests extends HostPopupListContractSupport {
    @MockitoBean JdbcClient jdbc;

    @Test
    void documentsOwnershipAuthenticationSuccessAndErrorResponses() throws Exception {
        // Given / When
        var result = mvc.perform(get("/v3/api-docs/popup")).andExpect(status().isOk()).andReturn();
        var document = JSON.readTree(result.getResponse().getContentAsString());
        var operation = document.path("paths").path("/api/host/popups/{popupId}").path("get");
        // Then
        assertTrue(operation.isObject(), "API-17 must be included in the popup OpenAPI group");
        assertFalse(operation.path("security").isEmpty());
        assertTrue(operation.path("security").toString().contains("bearerAuth"));
        for (String status : java.util.List.of("200", "400", "401", "404")) assertTrue(operation.path("responses").has(status));
        var response = schema(document, operation.path("responses").path("200").path("content").path("application/json").path("schema"));
        assertEquals("string", response.path("properties").path("code").path("type").asString());
        var data = schema(document, response.path("properties").path("data"));
        assertEquals(11, data.path("properties").size());
        assertEquals("string", data.path("properties").path("popupId").path("type").asString());
        assertEquals("date-time", data.path("properties").path("createdAt").path("format").asString());
        var slot = schema(document, data.path("properties").path("timeSlots").path("items"));
        assertEquals(4, slot.path("properties").size());
        assertEquals("integer", slot.path("properties").path("capacity").path("type").asString());
        assertEquals("string", slot.path("properties").path("slotId").path("type").asString());
    }

    private static JsonNode schema(JsonNode document, JsonNode node) {
        return node.path("$ref").isString() ? document.at(node.path("$ref").asString().substring(1)) : node;
    }
}
