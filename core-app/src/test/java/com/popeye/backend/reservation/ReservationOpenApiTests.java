package com.popeye.backend.reservation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
})
@AutoConfigureMockMvc
class ReservationOpenApiTests {

    private static final String DETAIL = "$.paths['/api/reservations/{reservationId}'].get";
    private static final String LIST = "$.paths['/api/members/me/reservations'].get";

    @Autowired MockMvc mvc;
    @MockitoBean JdbcClient jdbc;

    @Test
    void documentsBearerAuthenticationAndDetailResponsesInTheReservationGroup() throws Exception {
        // When / Then
        mvc.perform(get("/v3/api-docs/reservation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.type").value("http"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.bearerFormat").value("JWT"))
                .andExpect(jsonPath(DETAIL + ".security[0].bearerAuth").isArray())
                .andExpect(jsonPath(DETAIL + ".parameters[?(@.name == 'member')]").isEmpty())
                .andExpect(jsonPath(DETAIL + ".responses['200'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/ReservationDetailResponse"))
                .andExpect(jsonPath(DETAIL + ".responses['200'].headers['Cache-Control'].schema.example")
                        .value("no-store"))
                .andExpect(jsonPath(DETAIL + ".responses['401'].headers['Cache-Control'].schema.example")
                        .value("no-store"))
                .andExpect(jsonPath(DETAIL + ".responses['404'].content['application/json'].example.code")
                        .value("RESERVATION_NOT_FOUND"))
                .andExpect(jsonPath("$.paths['/api/popups']").doesNotExist());
    }

    @Test
    void documentsListPaginationAuthenticationAndExamples() throws Exception {
        // When / Then
        mvc.perform(get("/v3/api-docs/reservation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(LIST + ".security[0].bearerAuth").isArray())
                .andExpect(jsonPath(LIST + ".parameters[*].name")
                        .value(containsInAnyOrder("page", "size")))
                .andExpect(jsonPath(LIST + ".responses['200'].content['application/json']"
                        + ".examples.normalPage.value.code").value("MY_RESERVATION_LIST"))
                .andExpect(jsonPath(LIST + ".responses['200'].content['application/json']"
                        + ".examples.emptyPage.value.code").value("MY_RESERVATION_LIST"))
                .andExpect(jsonPath(LIST + ".responses['200'].content['application/json']"
                        + ".examples.normalPage.value.data.items[0].reservationId").value("42030"))
                .andExpect(jsonPath(LIST + ".responses['200'].content['application/json']"
                        + ".examples.emptyPage.value.data.items").isEmpty())
                .andExpect(jsonPath(LIST + ".responses['400'].content['application/json'].example.code")
                        .value("VALIDATION_FAILED"))
                .andExpect(jsonPath(LIST + ".responses['401'].content['application/json'].example.code")
                        .value("UNAUTHORIZED"));
    }

    @Test
    void listsTheReservationGroupInSwaggerUi() throws Exception {
        // When / Then
        mvc.perform(get("/v3/api-docs/swagger-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.urls[*].name").value(hasItem("reservation")));
    }
}
