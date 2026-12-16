package com.popeye.backend.common;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.hasKey;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** API-18 / FN-11. Verify the public HTTP contract and observable log output. */
@SpringBootTest(properties = "spring.autoconfigure.exclude="
        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
        + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ClientErrorApiTests {

    private static final String PATH = "/api/client-errors";
    private static final String REPORT = """
            {
              "message": "API-18 browser error",
              "stack": "at renderQueue (queue.js:42:9)",
              "url": "/popups/12/queue",
              "occurredAt": "2026-12-18T14:03:12+09:00"
            }
            """;

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JdbcClient jdbc;

    @Test
    void acceptsAnAnonymousReportWithNoResponseBodyAndLogsItsFields(CapturedOutput output) throws Exception {
        submit(REPORT)
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        assertThat(output.getAll().lines().filter(line -> line.contains("API-18 browser error")).toList())
                .singleElement()
                .satisfies(event -> assertThat(event)
                        .contains("message", "stack", "url", "occurredAt",
                                "at renderQueue (queue.js:42:9)", "/popups/12/queue")
                        .containsAnyOf("2026-12-18T14:03:12+09:00", "2026-12-18T05:03:12Z"));
    }

    @Test
    void logsThePagePathWithoutItsQueryFragmentOrRequestCredentials(CapturedOutput output) throws Exception {
        String report = REPORT.replace("API-18 browser error", "API-18 sanitized report")
                .replace("/popups/12/queue", "/popups/12/queue?trace=query-marker#fragment-marker");

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(report)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer auth-header-marker")
                        .cookie(new Cookie("session", "cookie-marker")))
                .andExpect(status().isNoContent());

        assertThat(output.getAll()).contains("API-18 sanitized report", "/popups/12/queue")
                .doesNotContain("query-marker", "fragment-marker", "auth-header-marker", "cookie-marker");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{",
        """
        {"message": {}, "stack": "stack", "url": "/", "occurredAt": "2026-12-18T14:03:12+09:00"}
        """,
        """
        {"message": "error", "stack": [], "url": "/", "occurredAt": "2026-12-18T14:03:12+09:00"}
        """,
        """
        {"message": "error", "stack": "stack", "url": [], "occurredAt": "2026-12-18T14:03:12+09:00"}
        """,
        """
        {"message": "error", "stack": "stack", "url": "/", "occurredAt": "not-a-date"}
        """,
        """
        {"message": "error", "stack": "stack", "url": "/", "occurredAt": "2026-12-18T14:03:12"}
        """
    })
    void rejectsMalformedJsonWrongFieldTypesAndInvalidOrOffsetlessTimestamps(String body) throws Exception {
        submit(body).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAnOversizedMessageEvenWhenTheRestOfTheReportIsValid() throws Exception {
        String report = REPORT.replace("API-18 browser error", "x".repeat(16 * 1024));
        submit(report).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAnOversizedBodyEvenWhenAllDecodedFieldsAreSmall() throws Exception {
        String report = " ".repeat(1024 * 1024) + REPORT;
        submit(report).andExpect(status().is(413));
    }

    @Test
    void documentsTheRequestAndNoContentResponseInOpenApi() throws Exception {
        String operation = "$.paths['" + PATH + "'].post";
        String request = operation + ".requestBody.content['application/json']";

        mvc.perform(get("/v3/api-docs/common"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(operation).exists())
                .andExpect(jsonPath(request + ".schema").exists())
                .andExpect(jsonPath(request).value(anyOf(hasKey("example"), hasKey("examples"))))
                .andExpect(jsonPath(operation + ".responses['204']").exists())
                .andExpect(jsonPath(operation + ".responses['204'].content").doesNotExist())
                .andExpect(jsonPath(operation + ".responses['400']").exists());
    }

    private ResultActions submit(String body) throws Exception {
        return mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
