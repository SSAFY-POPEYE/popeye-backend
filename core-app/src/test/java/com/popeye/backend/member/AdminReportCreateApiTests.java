package com.popeye.backend.member;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AdminReportCreateApiTests {
    private static final String URL = "/api/admin/reports";
    private static final String FROM = "2025-06-01T14:00:00+09:00";
    private static final String TO = "2025-06-01T14:02:00+09:00";
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpServer UPSTREAM = startUpstream();
    private static final AtomicInteger METRICS_CALLS = new AtomicInteger();
    private static final AtomicInteger AI_CALLS = new AtomicInteger();
    private static final AtomicReference<String> AI_INPUT = new AtomicReference<>();
    private static final AtomicReference<String> METRICS_MODE = new AtomicReference<>();
    private static final AtomicReference<String> AI_MODE = new AtomicReference<>();
    private static final AtomicReference<String> AI_EVIDENCE = new AtomicReference<>();
    private static volatile CountDownLatch metricsEntered;
    private static volatile CountDownLatch releaseMetrics;
    private static volatile CountDownLatch releaseAi;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokenIssuer tokens;
    private Long admin;
    private Long user;
    private final String memo = "LT-01 " + UUID.randomUUID();
    private final String key = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void upstreamProperties(DynamicPropertyRegistry properties) {
        String url = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        properties.add("popeye.report.prometheus-url", () -> url + "/api/v1/query_range");
        properties.add("popeye.report.prometheus-query", () -> "report_values{window=\"%WINDOW%\"}");
        properties.add("popeye.report.ai-url", () -> url + "/v1/chat/completions");
        properties.add("popeye.report.ai-model", () -> "test-model");
        properties.add("popeye.report.analysis-poll-ms", () -> "50");
    }

    @BeforeEach
    void prepare() {
        METRICS_CALLS.set(0);
        AI_CALLS.set(0);
        AI_INPUT.set(null);
        METRICS_MODE.set("data");
        AI_MODE.set("valid");
        AI_EVIDENCE.set(null);
        metricsEntered = new CountDownLatch(1);
        releaseMetrics = new CountDownLatch(1);
        releaseAi = new CountDownLatch(1);
    }

    @AfterEach
    void cleanup() {
        releaseMetrics.countDown();
        releaseAi.countDown();
        if (admin != null) {
            if (jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_name = 'admin_report_requests'
                    """).query(Integer.class).single() > 0) {
                jdbc.sql("DELETE FROM admin_report_requests WHERE admin_id = ?").param(admin).update();
            }
            jdbc.sql("DELETE FROM admin_reports WHERE memo = ?").param(memo).update();
            jdbc.sql("DELETE FROM users WHERE id = ?").param(admin).update();
        }
        if (user != null) jdbc.sql("DELETE FROM users WHERE id = ?").param(user).update();
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @Test
    void createsWithAnalyzingAndReplaysTheSameReport() throws Exception {
        long member = admin();
        String id = create(member, key, FROM, TO, memo)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("ADMIN_REPORT_CREATED"))
                .andExpect(jsonPath("$.data.aiStatus").value("ANALYZING"))
                .andReturn().getResponse().getContentAsString();
        String reportId = JSON.readTree(id).path("data").path("reportId").asString();

        create(member, key, FROM, TO, memo)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportId").value(reportId));

        assertEquals(1, METRICS_CALLS.get());
        mvc.perform(get(URL).header("Authorization", "Bearer " + tokens.issue(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].reportId").value(reportId));
        awaitStatus(reportId, "COMPLETED");
        assertEquals(1, AI_CALLS.get());
        var aiInput = JSON.readTree(AI_INPUT.get()).path("messages").get(1).path("content").asString();
        assertTrue(aiInput.contains(memo));
        assertFalse(aiInput.contains("@example.test"));
        assertFalse(aiInput.contains("01000000000"));
        var metrics = JSON.readTree(column(reportId, "metrics_json"));
        assertEquals(2, metrics.path("rows").size());
        assertEquals(15, metrics.path("rows").get(0).path("values").size());
        assertEquals(12, metrics.path("rows").get(0).path("values").path("ticketRequests").asInt());
        assertTrue(metrics.path("rows").get(0).path("values").path("queueWaiting").isNull());
        assertEquals("0", column(reportId, "evidence_mismatch_count"));
    }

    @Test
    void ignoresPercentileNamesInGmsEvidenceWithMissingMeasurements() throws Exception {
        AI_EVIDENCE.set("14:43:30~14:44:30: ticketP50Ms=null, ticketP99Ms=null, "
                + "reservationP50Ms=null, reservationP99Ms=null, queueWaiting=null.");
        String reportId = newReport(admin());
        awaitStatus(reportId, "COMPLETED");
        assertEquals("0", column(reportId, "evidence_mismatch_count"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ticketP99Ms는 12.0ms, reservationP50Ms=26ms | 0",
            "번호표 p50은 12ms, 예약 P99는 26ms | 0",
            "ticketP50Ms=50ms, reservationP99Ms=99ms | 2",
            "p99=1,234.5ms, ticketP50Ms=-3.25ms, 번호표 12건 | 2"
    })
    void checksActualValuesNextToPercentileLabels(String evidence, String expected) throws Exception {
        AI_EVIDENCE.set(evidence);
        String reportId = newReport(admin());
        awaitStatus(reportId, "COMPLETED");
        assertEquals(expected, column(reportId, "evidence_mismatch_count"));
    }

    @Test
    void completionDoesNotWaitForTheAiAndStoresUnsupportedEvidence() throws Exception {
        AI_MODE.set("hold");
        String reportId = newReport(admin());
        await(() -> AI_CALLS.get() == 1);
        assertEquals("ANALYZING", column(reportId, "ai_status"));
        releaseAi.countDown();
        awaitStatus(reportId, "COMPLETED");
        assertEquals("1", column(reportId, "evidence_mismatch_count"));
    }

    @Test
    void retriesMalformedAiResponseOnceAndPreservesMetricsOnFailure() throws Exception {
        AI_MODE.set("invalid");
        String reportId = newReport(admin());
        awaitStatus(reportId, "FAILED");
        assertEquals(2, AI_CALLS.get());
        assertNotNull(column(reportId, "metrics_json"));
        assertNull(column(reportId, "ai_json"));
    }

    @Test
    void acceptsTheFullSixtyMinutesAndLimitsTheResultToSixtyRows() throws Exception {
        var response = create(admin(), key, FROM, "2025-06-01T15:00:00+09:00", memo)
                .andExpect(status().isCreated()).andReturn().getResponse();
        String reportId = JSON.readTree(response.getContentAsString()).path("data").path("reportId").asString();

        awaitStatus(reportId, "COMPLETED");
        var rows = JSON.readTree(column(reportId, "metrics_json")).path("rows");
        assertEquals(60, rows.size());
        assertEquals(FROM, rows.get(0).path("from").asString());
        assertEquals("2025-06-01T15:00:00+09:00", rows.get(59).path("to").asString());
    }

    @Test
    void retriesInvalidAiFormatAndCompletesWhenTheSecondResponseIsValid() throws Exception {
        AI_MODE.set("invalid-first");
        String reportId = newReport(admin());
        awaitStatus(reportId, "COMPLETED");
        assertEquals(2, AI_CALLS.get());
        assertNotNull(column(reportId, "ai_json"));
    }

    @Test
    void upstreamAiErrorIsNotRetriedAndLeavesTheNumbersAvailable() throws Exception {
        AI_MODE.set("unavailable");
        String reportId = newReport(admin());
        awaitStatus(reportId, "FAILED");
        assertEquals(1, AI_CALLS.get());
        assertNotNull(column(reportId, "metrics_json"));
    }

    @Test
    void missingMetricsAndOutageDoNotCreateReportsAndTheSameKeyCanBeRetried() throws Exception {
        long member = admin();
        METRICS_MODE.set("unavailable");
        create(member, key, FROM, TO, memo).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("METRICS_UNAVAILABLE"));
        METRICS_MODE.set("empty");
        create(member, key, FROM, TO, memo).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("REPORT_NO_METRICS"));
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM admin_reports WHERE memo = ?")
                .param(memo).query(Integer.class).single());
        assertEquals(0, AI_CALLS.get());

        METRICS_MODE.set("data");
        awaitStatus(newReport(member), "COMPLETED");
    }

    @Test
    void activeClaimRejectsDuplicatesAndDifferingBodiesWithoutDoubleAggregation() throws Exception {
        long member = admin();
        METRICS_MODE.set("hold");
        try (var executor = Executors.newSingleThreadExecutor()) {
            var original = executor.submit(() -> newReport(member));
            try {
                assertTrue(metricsEntered.await(3, TimeUnit.SECONDS));
                create(member, key, FROM, TO, memo)
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("REQUEST_IN_PROGRESS"));
                create(member, key, FROM, TO, memo + " modified")
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
            } finally {
                releaseMetrics.countDown();
            }
            awaitStatus(original.get(5, TimeUnit.SECONDS), "COMPLETED");
        }
        assertEquals(1, METRICS_CALLS.get());
        assertEquals(1, AI_CALLS.get());
    }

    @Test
    void requiresAuthenticationAndCurrentAdminRole() throws Exception {
        mvc.perform(request(key, FROM, TO, memo)).andExpect(status().isUnauthorized());
        user = member("USER");
        mvc.perform(request(key, FROM, TO, memo).header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertEquals(0, METRICS_CALLS.get());
    }

    @ParameterizedTest
    @CsvSource({"from,2025-06-01T14:00:00", "to,2025-06-01T14:00:00+09:00",
            "to,2025-06-01T15:00:01+09:00", "to,2090-06-01T15:00:00+09:00",
            "memo,' '", "Idempotency-Key,not-a-uuid"})
    void validatesInputBeforeCallingMonitoring(String field, String invalid) throws Exception {
        create(admin(), field.equals("Idempotency-Key") ? invalid : key, field.equals("from") ? invalid : FROM,
                field.equals("to") ? invalid : TO, field.equals("memo") ? invalid : memo)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field));
        assertEquals(0, METRICS_CALLS.get());
    }

    private String newReport(long member) throws Exception {
        var response = create(member, key, FROM, TO, memo).andExpect(status().isCreated()).andReturn().getResponse();
        return JSON.readTree(response.getContentAsString()).path("data").path("reportId").asString();
    }

    private void awaitStatus(String report, String expected) throws Exception {
        await(() -> expected.equals(column(report, "ai_status")));
    }

    private static void await(java.util.function.BooleanSupplier result) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !result.getAsBoolean()) Thread.sleep(20);
        assertTrue(result.getAsBoolean());
    }

    private String column(String report, String name) {
        return jdbc.sql("SELECT " + name + " FROM admin_reports WHERE id = ?").param(Long.parseLong(report))
                .query((row, index) -> java.util.Optional.ofNullable(row.getString(1))).single().orElse(null);
    }

    private long admin() {
        admin = member("ADMIN");
        return admin;
    }

    private long member(String role) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO users (email, password_hash, name, birth_date, gender, phone, role)
                VALUES (?, 'fixture', 'Private report fixture', '2000-01-01', 'UNDISCLOSED', '01000000000', ?)
                """).param("api20-" + UUID.randomUUID() + "@example.test").param(role).update(key, "id");
        return key.getKey().longValue();
    }

    private ResultActions create(long member, String key, String from, String to, String memo) throws Exception {
        return mvc.perform(request(key, from, to, memo).header("Authorization", "Bearer " + tokens.issue(member)));
    }

    private static MockHttpServletRequestBuilder request(String key, String from, String to, String memo) {
        return post(URL).contentType("application/json").header("Idempotency-Key", key)
                .content(JSON.writeValueAsString(Map.of("from", from, "to", to, "memo", memo)));
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/query_range", AdminReportCreateApiTests::metrics);
            server.createContext("/v1/chat/completions", AdminReportCreateApiTests::analysis);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void metrics(HttpExchange exchange) throws IOException {
        METRICS_CALLS.incrementAndGet();
        String mode = METRICS_MODE.get();
        if ("hold".equals(mode)) {
            metricsEntered.countDown();
            awaitLatch(releaseMetrics);
        }
        if ("unavailable".equals(mode)) {
            reply(exchange, 503, Map.of());
            return;
        }
        Map<String, String> form = new LinkedHashMap<>();
        for (String entry : new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split("&")) {
            String[] pair = entry.split("=", 2);
            form.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        BigDecimal start = new BigDecimal(form.get("start"));
        BigDecimal finish = new BigDecimal(form.get("end"));
        var results = "empty".equals(mode) ? List.of() : List.of(Map.of(
                "metric", Map.of("report_metric", "ticketRequests"),
                "values", List.of(List.of(start, "12"), List.of(finish, "26"))));
        reply(exchange, 200, Map.of("status", "success", "data", Map.of("resultType", "matrix", "result", results)));
    }

    private static void analysis(HttpExchange exchange) throws IOException {
        AI_CALLS.incrementAndGet();
        AI_INPUT.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String mode = AI_MODE.get();
        if ("hold".equals(mode)) awaitLatch(releaseAi);
        if ("unavailable".equals(mode)) {
            reply(exchange, 500, Map.of());
            return;
        }
        boolean invalid = "invalid".equals(mode) || ("invalid-first".equals(mode) && AI_CALLS.get() == 1);
        String evidence = AI_EVIDENCE.get();
        if (evidence == null) evidence = "14:00 번호표 " + ("hold".equals(mode) ? 999 : 12) + "건";
        String article = invalid ? "{}" : """
                {"summary":"번호표 요청이 있었습니다.",
                 "phases":[{"from":"14:00:00","to":"14:01:00","situation":"요청 관측"}],
                 "bottleneck":{"where":"번호표 API","evidence":[%s]},
                 "nextActions":["같은 조건에서 다시 측정합니다."]}
                """.formatted(JSON.writeValueAsString(evidence));
        reply(exchange, 200, Map.of("choices", List.of(Map.of("message", Map.of("content", article)))));
    }

    private static void awaitLatch(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) throw new IOException("Test did not release upstream response");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException(exception);
        }
    }

    private static void reply(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] body = JSON.writeValueAsBytes(payload);
        try (exchange) {
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
