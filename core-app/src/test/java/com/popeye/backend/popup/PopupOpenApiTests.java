package com.popeye.backend.popup;

import java.util.List;

import com.popeye.backend.popup.dto.PopupListResponse;
import com.popeye.backend.popup.dto.PopupListResponse.Data;
import com.popeye.backend.popup.service.PopupListService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
    "popeye.popups.pagination.default-page=0",
    "popeye.popups.pagination.default-size=20",
    "popeye.popups.pagination.max-size=100"
})
@AutoConfigureMockMvc
class PopupOpenApiTests {

    @Autowired MockMvc mvc;
    @MockitoBean JdbcClient jdbc;
    @MockitoBean PopupListService popupList;

    @Test
    void documentsPaginationResponseSchemasAndExamples() throws Exception {
        mvc.perform(get("/v3/api-docs/popup"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/popups'].get.security").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/popups'].get.parameters[?(@.name == 'page')].schema.default")
                        .value(containsInAnyOrder(0)))
                .andExpect(jsonPath("$.paths['/api/popups'].get.parameters[?(@.name == 'size')].schema.default")
                        .value(containsInAnyOrder(20)))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['200'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/PopupListResponse"))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['200'].content['application/json']"
                        + ".examples.emptyPage.value.data.items").isEmpty())
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['200'].content['application/json']"
                        + ".examples.emptyPage.value.data.totalElements").value(453))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['200'].content['application/json']"
                        + ".examples.emptyPage.value.data.hasNext").value(false))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['200'].content['application/json']"
                        + ".examples.normalPage.value.data.items[0].popupId").isString())
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['200'].headers['Cache-Control'].schema.example")
                        .value("no-store"))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['400'].headers['Cache-Control'].schema.example")
                        .value("no-store"))
                .andExpect(jsonPath("$.components.schemas.PopupListItem.properties.status.enum")
                        .value(containsInAnyOrder("UPCOMING", "OPEN", "SOLD_OUT")))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['400'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/PopupValidationError"))
                .andExpect(jsonPath("$.paths['/api/popups'].get.responses['400'].content['application/json']"
                        + ".examples.invalidPage.value.fieldErrors[0].field").value("page"));
    }

    @Test
    void exposesApiGroupsInSwaggerUi() throws Exception {
        mvc.perform(get("/v3/api-docs/swagger-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.urls[*].name").value(containsInAnyOrder("auth", "popup", "reservation", "common", "admin")));

        mvc.perform(get("/v3/api-docs/admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/admin/reports'].get.security[0].bearerAuth").isArray())
                .andExpect(jsonPath("$.paths['/api/admin/reports'].get.responses['403']").exists());

        mvc.perform(get("/v3/api-docs/auth"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/auth/signup'].post").exists())
                .andExpect(jsonPath("$.paths['/api/auth/login'].post").exists())
                .andExpect(jsonPath("$.paths['/api/popups']").doesNotExist());
    }

    @Test
    void returnsDocumentedResponsesWithoutAuthentication() throws Exception {
        when(popupList.findPage(10000, 20)).thenReturn(PopupListResponse.of(new Data(List.of(), 10000, 20, 453, 23, false)));

        mvc.perform(get("/api/popups").param("page", "10000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.page").value(10000))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.totalPages").value(23));

        mvc.perform(get("/api/popups").param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("page"))
                .andExpect(jsonPath("$.fieldErrors[0].reason").value("0 이상의 정수를 입력해 주세요."));
    }

    @Test
    void documentsPopupCreationEnvelopeForBothFirstSuccessAndReplay() throws Exception {
        // Given / When
        var result = mvc.perform(get("/v3/api-docs/popup")).andExpect(status().isOk()).andReturn();
        var document = new tools.jackson.databind.json.JsonMapper().readTree(result.getResponse().getContentAsString());
        var operation = document.path("paths").path("/api/host/popups").path("post");
        // Then: follow schema references instead of fixing Java response-class names in the test.
        for (String status : List.of("201", "200")) {
            var response = schema(document, operation.path("responses").path(status)
                    .path("content").path("application/json").path("schema"));
            org.junit.jupiter.api.Assertions.assertEquals("string", response.path("properties").path("code").path("type").asString());
            var data = schema(document, response.path("properties").path("data"));
            org.junit.jupiter.api.Assertions.assertEquals("string", data.path("properties").path("popupId").path("type").asString());
            org.junit.jupiter.api.Assertions.assertEquals("string", data.path("properties").path("createdAt").path("type").asString());
            org.junit.jupiter.api.Assertions.assertEquals("date-time", data.path("properties").path("createdAt").path("format").asString());
        }
    }

    @Test
    void managementItemDocumentsCreatedAtAndEndedWithoutChangingPublicItems() throws Exception {
        // Given / When
        var response = mvc.perform(get("/v3/api-docs/popup")).andExpect(status().isOk()).andReturn();
        var document = new tools.jackson.databind.json.JsonMapper().readTree(response.getResponse().getContentAsString());
        var managed = listItemSchema(document, "/api/host/popups");
        var publicItem = listItemSchema(document, "/api/popups");
        // Then
        org.junit.jupiter.api.Assertions.assertEquals(8, managed.path("properties").size());
        org.junit.jupiter.api.Assertions.assertEquals("date-time", managed.path("properties").path("createdAt").path("format").asString());
        org.junit.jupiter.api.Assertions.assertTrue(managed.path("properties").path("status").path("enum").toString().contains("\"ENDED\""));
        org.junit.jupiter.api.Assertions.assertFalse(publicItem.path("properties").has("createdAt"));
        org.junit.jupiter.api.Assertions.assertFalse(publicItem.path("properties").path("status").path("enum").toString().contains("\"ENDED\""));
    }

    private static tools.jackson.databind.JsonNode listItemSchema(tools.jackson.databind.JsonNode document, String path) {
        var response = schema(document, document.path("paths").path(path).path("get").path("responses").path("200")
                .path("content").path("application/json").path("schema"));
        var data = schema(document, response.path("properties").path("data"));
        return schema(document, data.path("properties").path("items").path("items"));
    }

    private static tools.jackson.databind.JsonNode schema(tools.jackson.databind.JsonNode document,
            tools.jackson.databind.JsonNode schema) {
        if (schema.path("$ref").isString()) {
            String reference = schema.path("$ref").asString();
            org.junit.jupiter.api.Assertions.assertTrue(reference.startsWith("#/"));
            return document.at(reference.substring(1));
        }
        return schema;
    }
}
