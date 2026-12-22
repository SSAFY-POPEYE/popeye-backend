package com.popeye.backend.member;

import com.popeye.backend.queue.QueueSynchronizer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.hikari.minimum-idle=0",
        "popeye.queue.independent=true",
        "popeye.queue.sync-ms=50"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminReportReanalysisApiTests {
    private static final String PATH = "/api/admin/reports/{reportId}/ai-analysis";
    private static final String METRICS = """
            {"rows":[{"from":"2026-12-20T14:00:00+09:00","to":"2026-12-20T14:01:00+09:00",
                      "values":{"ticketRequests":12,"reservationSoldOut":0}}]}
            """;
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpServer AI = mockAi();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<String> INPUT = new AtomicReference<>();
    private static final AtomicReference<String> MODE = new AtomicReference<>();
    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch release;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokenIssuer tokens;
    @MockitoBean QueueSynchronizer queueSync;
    @MockitoSpyBean(name = "adminReportMetrics") Object monitoring;

    private final List<Long> members = new ArrayList<>();
    private final List<Long> reports = new ArrayList<>();

    @DynamicPropertySource
    static void upstreamProperties(DynamicPropertyRegistry properties) {
        properties.add("popeye.report.prometheus-url", () -> "false");
        properties.add("popeye.report.ai-url", () -> "http://127.0.0.1:" + AI.getAddress().getPort() + "/v1/chat/completions");
        properties.add("popeye.report.ai-model", () -> "test-model");
        properties.add("popeye.report.analysis-poll-ms", () -> "50");
    }

    @BeforeEach
    void prepare() {
        CALLS.set(0);
        INPUT.set(null);
        MODE.set("valid");
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
    }

    @AfterEach
    void cleanup() {
        release.countDown();
        reports.forEach(id -> jdbc.sql("DELETE FROM admin_reports WHERE id = ?").param(id).update());
        members.forEach(id -> jdbc.sql("DELETE FROM users WHERE id = ?").param(id).update());
    }

    @AfterAll
    static void stopMock() {
        AI.stop(0);
    }

    @Test
    void failedReportCanBeReanalyzedUsingOnlyItsSavedData() throws Exception {
        String auth = bearer("ADMIN");
        long id = report("FAILED", METRICS, null, 0);
        var metricsBefore = field(id, "metrics_json");

        assertAccepted(auth, id);
        await(() -> "COMPLETED".equals(field(id, "ai_status")));

        assertEquals(metricsBefore, field(id, "metrics_json"));
        assertEquals(1, CALLS.get());
        var prompt = JSON.readTree(INPUT.get()).path("messages").get(1).path("content").asString();
        var input = JSON.readTree(prompt);
        assertEquals("LT-01 재분석", input.path("memo").asString());
        assertEquals(JSON.readTree(METRICS), input.path("metrics"));
        assertEquals(2, input.size());
        mvc.perform(get("/api/admin/reports/{reportId}", id).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.aiStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.evidenceMismatch").value(false))
                .andExpect(jsonPath("$.data.metrics.rows[0].values.ticketRequests").value(12));
        mvc.perform(get("/api/admin/reports").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].aiStatus").value("COMPLETED"));
        verifyNoInteractions(monitoring);
    }

    @Test
    void queueKeepsSynchronizingWhileReanalysisWaitsForAi() throws Exception {
        // Given
        String auth = bearer("ADMIN");
        long id = report("FAILED", METRICS, null, 0);
        MODE.set("hold");

        // When
        assertAccepted(auth, id);
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            clearInvocations(queueSync);

            // Then
            verify(queueSync, timeout(2000).atLeast(2)).runOnce();
            assertEquals("ANALYZING", field(id, "ai_status"));
        } finally {
            release.countDown();
        }
        await(() -> "COMPLETED".equals(field(id, "ai_status")));
    }

    @Test
    void concurrentRetriesShareOneAnalysisAndLaterRetriesDoNotExtendItsLease() throws Exception {
        String auth = bearer("ADMIN");
        long id = report("COMPLETED", METRICS, "{}", 1);
        MODE.set("hold");
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); assertAccepted(auth, id); return null; });
            var second = executor.submit(() -> { start.await(); assertAccepted(auth, id); return null; });
            start.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        }

        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var before = field(id, "analysis_lease_until");
            var token = field(id, "analysis_token");
            assertNotNull(before);
            assertNotNull(token);
            assertAccepted(auth, id);
            assertEquals(before, field(id, "analysis_lease_until"));
            assertEquals(token, field(id, "analysis_token"));
            mvc.perform(get("/api/admin/reports/{reportId}", id).header("Authorization", auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.aiStatus").value("ANALYZING"))
                    .andExpect(jsonPath("$.data.ai").hasJsonPath())
                    .andExpect(jsonPath("$.data.ai").isEmpty())
                    .andExpect(jsonPath("$.data.evidenceMismatch").value(false));
        } finally {
            release.countDown();
        }
        await(() -> "COMPLETED".equals(field(id, "ai_status")));
        assertEquals(1, CALLS.get());
        assertEquals("1", field(id, "evidence_mismatch_count"));
        verifyNoInteractions(monitoring);
    }

    @Test
    void retryFailureKeepsMetricsAndClearsThePreviousAnalysis() throws Exception {
        MODE.set("unavailable");
        String auth = bearer("ADMIN");
        long id = report("COMPLETED", METRICS, "{}", 7);
        var originalMetrics = field(id, "metrics_json");

        assertAccepted(auth, id);
        await(() -> "FAILED".equals(field(id, "ai_status")));

        assertEquals(originalMetrics, field(id, "metrics_json"));
        assertNull(field(id, "ai_json"));
        assertEquals("0", field(id, "evidence_mismatch_count"));
        assertEquals(1, CALLS.get());
        verifyNoInteractions(monitoring);
    }

    @Test
    void existingAnalyzingReportReturnsAcceptedWithoutChangingItsSchedule() throws Exception {
        String auth = bearer("ADMIN");
        long id = report("ANALYZING", METRICS, null, 0);
        jdbc.sql("UPDATE admin_reports SET analysis_ready_at = UTC_TIMESTAMP(6) + INTERVAL 1 HOUR WHERE id = ?")
                .param(id).update();
        var original = field(id, "analysis_ready_at");

        assertAccepted(auth, id);

        assertEquals(original, field(id, "analysis_ready_at"));
        assertEquals(0, CALLS.get());
        verifyNoInteractions(monitoring);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "{\"rows\":[]}")
    void legacyReportWithoutMetricsReturns422AndStaysFailed(String metrics) throws Exception {
        String auth = bearer("ADMIN");
        long id = report("FAILED", metrics, null, 0);

        request(auth, id).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("REPORT_NO_METRICS"));
        assertEquals("FAILED", field(id, "ai_status"));
        assertEquals(0, CALLS.get());
        verifyNoInteractions(monitoring);
    }

    @Test
    void unauthorizedAndRegularUsersCannotChangeTheReport() throws Exception {
        long id = report("FAILED", METRICS, null, 0);
        mvc.perform(post(PATH, id))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        String auth = bearer("USER");
        request(auth, id).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        request(auth, "bad-id").andExpect(status().isForbidden());
        assertEquals("FAILED", field(id, "ai_status"));
        assertEquals(0, CALLS.get());
    }

    @Test
    void missingReportReturns404() throws Exception {
        request(bearer("ADMIN"), Long.MAX_VALUE).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPORT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("찾을 수 없는 리포트예요"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "+1", "9223372036854775808"})
    void invalidIdsReturnFieldErrors(String id) throws Exception {
        request(bearer("ADMIN"), id).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("reportId"));
    }

    @Test
    void openApiDocumentsThePostAndItsBearerRequirement() throws Exception {
        mvc.perform(get("/v3/api-docs/admin")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/admin/reports/{reportId}/ai-analysis'].post.security[0].bearerAuth").isArray())
                .andExpect(jsonPath("$.paths['/api/admin/reports/{reportId}/ai-analysis'].post.responses['202']").exists());
    }

    private void assertAccepted(String auth, long id) throws Exception {
        request(auth, id).andExpect(status().isAccepted())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("ADMIN_REPORT_AI_STARTED"))
                .andExpect(jsonPath("$.data.reportId").value(Long.toString(id)))
                .andExpect(jsonPath("$.data.aiStatus").value("ANALYZING"));
    }

    private ResultActions request(String auth, Object id) throws Exception {
        return mvc.perform(post(PATH, id).header("Authorization", auth));
    }

    private String bearer(String role) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO users (email, password_hash, name, birth_date, gender, phone, role)
                VALUES (?, 'fixture', 'Private fixture', '2000-01-01', 'UNDISCLOSED', '01000000000', ?)
                """).param("api22-" + UUID.randomUUID() + "@example.test").param(role).update(key, "id");
        long id = key.getKey().longValue();
        members.add(id);
        return "Bearer " + tokens.issue(id);
    }

    private long report(String status, String metrics, String analysis, int mismatch) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO admin_reports
                    (memo, range_start, range_end, created_at, ai_status, metrics_json, ai_json, evidence_mismatch_count)
                VALUES ('LT-01 재분석', '2026-12-20 05:00:00', '2026-12-20 05:01:00', '2026-12-20 05:01:00', ?, ?, ?, ?)
                """).param(status).param(metrics).param(analysis).param(mismatch).update(key, "id");
        long id = key.getKey().longValue();
        reports.add(id);
        return id;
    }

    private String field(long reportId, String name) {
        Object field = jdbc.sql("SELECT " + name + " FROM admin_reports WHERE id = ?").param(reportId)
                .query().singleRow().get(name);
        return field == null ? null : field.toString();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !condition.getAsBoolean()) Thread.sleep(20);
        assertTrue(condition.getAsBoolean());
    }

    private static HttpServer mockAi() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", AdminReportReanalysisApiTests::respond);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            CALLS.incrementAndGet();
            INPUT.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String mode = MODE.get();
            if ("hold".equals(mode)) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test did not release AI response");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IOException(exception);
                }
            }
            if ("unavailable".equals(mode)) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            String analysis = """
                    {"summary":"번호표 요청을 확인했어요.",
                     "phases":[{"from":"14:00:00","to":"14:01:00","situation":"요청 관측"}],
                     "bottleneck":{"where":"번호표 API","evidence":["14:00 번호표 %d건"]},
                     "nextActions":["같은 조건으로 다시 측정해요."]}
                    """.formatted("hold".equals(mode) ? 999 : 12);
            byte[] body = JSON.writeValueAsBytes(Map.of("choices", List.of(Map.of("message", Map.of("content", analysis)))));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
