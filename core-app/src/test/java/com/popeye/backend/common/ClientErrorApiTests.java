package com.popeye.backend.common;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.hasKey;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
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
              "eventId": "%s",
              "message": "API-18 browser error",
              "stack": "at renderQueue (queue.js:42:9)",
              "pagePath": "/popups/12/queue",
              "errorType": "RENDER_ERROR",
              "occurredAt": "2026-12-18T14:03:12+09:00"
            }
            """;

    @Autowired
    private MockMvc mvc;

    @MockitoSpyBean
    private StringRedisTemplate redis;

    @MockitoBean
    private JdbcClient jdbc;

    @Test
    void acceptsAnAnonymousReportAndLogsItsFields(CapturedOutput output) throws Exception {
        UUID eventId = UUID.randomUUID();
        submit(REPORT.formatted(eventId))
                .andExpect(status().isAccepted())
                .andExpect(content().json("""
                        {"code":"CLIENT_ERROR_ACCEPTED","data":{"eventId":"%s"}}
                        """.formatted(eventId)));

        assertThat(output.getAll().lines().filter(line -> line.contains("API-18 browser error")).toList())
                .singleElement()
                .satisfies(event -> assertThat(event)
                        .contains("message", "stack", "pagePath", "occurredAt", "receivedAt",
                                "at renderQueue (queue.js:42:9)", "/popups/12/queue",
                                "RENDER_ERROR", eventId.toString())
                        .containsAnyOf("2026-12-18T14:03:12+09:00", "2026-12-18T05:03:12Z"));
    }

    @Test
    void logsThePagePathWithoutItsQueryFragmentOrRequestCredentials(CapturedOutput output) throws Exception {
        String report = REPORT.formatted(UUID.randomUUID()).replace("API-18 browser error", "API-18 sanitized report")
                .replace("/popups/12/queue", "/popups/12/queue?trace=query-marker#fragment-marker")
                .replace("queue.js:42:9", "https://example.test/queue.js?trace=stack-query#stack-fragment");

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(report)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer auth-header-marker")
                        .cookie(new Cookie("session", "cookie-marker")))
                .andExpect(status().isAccepted());

        assertThat(output.getAll()).contains("API-18 sanitized report", "/popups/12/queue", "https://example.test/queue.js")
                .doesNotContain("query-marker", "fragment-marker", "stack-query", "stack-fragment",
                        "auth-header-marker", "cookie-marker");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"message\": {}",
        "\"stack\": []",
        "\"pagePath\": []",
        "\"occurredAt\": \"not-a-date\"",
        "\"occurredAt\": \"2026-12-18T14:03:12\"",
        "\"eventId\": \"1-1-1-1-1\"",
        "\"errorType\": \"UNKNOWN\""
    })
    void rejectsInvalidFieldsWhenTheRestOfTheReportIsValid(String invalidField) throws Exception {
        String field = invalidField.substring(0, invalidField.indexOf(':'));
        String report = REPORT.formatted(UUID.randomUUID())
                .replaceFirst(field + ": \"[^\"]*\"", java.util.regex.Matcher.quoteReplacement(invalidField));
        submit(report).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        submit("{").andExpect(status().isBadRequest());
    }

    @Test
    void acceptsDuplicateEventIdsButLogsOnlyTheFirstReport(CapturedOutput output) throws Exception {
        UUID eventId = UUID.randomUUID();
        String report = REPORT.formatted(eventId).replace("API-18 browser error", "API-18 deduplicated report")
                .replace("\"stack\": \"at renderQueue (queue.js:42:9)\",", "\"appVersion\": \"example-1.0.0\",");

        submit(report).andExpect(status().isAccepted()).andExpect(jsonPath("$.data.eventId").value(eventId.toString()));
        submit(report).andExpect(status().isAccepted()).andExpect(jsonPath("$.data.eventId").value(eventId.toString()));

        assertThat(output.getAll().lines().filter(line -> line.contains("API-18 deduplicated report")).toList())
                .singleElement().satisfies(event -> assertThat(event).contains("example-1.0.0"));
        assertThat(redis.getExpire("popeye:client-errors:" + eventId, TimeUnit.SECONDS))
                .isBetween(86_390L, 86_400L);
    }

    @Test
    void acceptsAndLogsEachReportWhenRedisIsUnavailable(CapturedOutput output) throws Exception {
        UUID eventId = UUID.randomUUID();
        String report = REPORT.formatted(eventId).replace("API-18 browser error", "API-18 Redis outage report");
        var values = spy(redis.opsForValue());
        doThrow(new RedisConnectionFailureException("Test Redis outage")).when(values)
                .setIfAbsent("popeye:client-errors:" + eventId, "1", Duration.ofHours(24));
        doReturn(values).when(redis).opsForValue();

        submit(report).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value("CLIENT_ERROR_ACCEPTED"))
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()));
        submit(report).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()));

        assertThat(output.getAll().lines().filter(line -> line.contains("API-18 Redis outage report")).toList())
                .hasSize(2);
    }

    @Test
    void rejectsAnOversizedMessageEvenWhenTheRestOfTheReportIsValid() throws Exception {
        String report = REPORT.formatted(UUID.randomUUID()).replace("API-18 browser error", "x".repeat(1_001));
        submit(report).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAnOversizedBodyEvenWhenAllDecodedFieldsAreSmall() throws Exception {
        String body = REPORT.formatted(UUID.randomUUID());
        int padding = 16 * 1024 - body.length();
        submit(" ".repeat(padding) + body).andExpect(status().isAccepted());
        submit(" ".repeat(padding + 1) + body).andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void documentsTheRequestAndAcceptedResponseInOpenApi() throws Exception {
        String operation = "$.paths['" + PATH + "'].post";
        String request = operation + ".requestBody.content['application/json']";

        mvc.perform(get("/v3/api-docs/common"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(operation).exists())
                .andExpect(jsonPath(request + ".schema").exists())
                .andExpect(jsonPath(request).value(anyOf(hasKey("example"), hasKey("examples"))))
                .andExpect(jsonPath(operation + ".responses['202'].content['application/json'].schema").exists())
                .andExpect(jsonPath(operation + ".responses['400']").exists())
                .andExpect(jsonPath(operation + ".responses['413'].content['application/json'].schema").exists());
    }

    private ResultActions submit(String body) throws Exception {
        return mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
