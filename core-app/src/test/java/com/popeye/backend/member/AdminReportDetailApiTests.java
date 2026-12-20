package com.popeye.backend.member;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"popeye.report.prometheus-url=false", "popeye.report.ai-url="})
@AutoConfigureMockMvc
@Transactional
class AdminReportDetailApiTests {
    private static final String PATH = "/api/admin/reports/{id}";
    private static final JsonMapper JSON = new JsonMapper();
    private static final List<String> METRIC_KEYS = List.of(
            "ticketRequests", "ticketSucceeded", "ticketRejected", "ticketP50Ms", "ticketP99Ms", "queueWaiting",
            "currentEntryNumber", "reservationRequests", "reservationSucceeded", "reservationSoldOut",
            "reservationP50Ms", "reservationP99Ms", "serverErrors", "dbConnectionWaits", "redisResponseMs");
    private static final String METRICS = """
            {"rows":[
              {"from":"2026-12-20T14:00:00+09:00","to":"2026-12-20T14:01:00+09:00",
               "values":{"ticketRequests":200000,"ticketSucceeded":196420,"ticketRejected":3580,"ticketP50Ms":120,
                         "ticketP99Ms":1840,"queueWaiting":195220,"currentEntryNumber":1200,
                         "reservationRequests":1150,"reservationSucceeded":1100,"reservationSoldOut":0,
                         "reservationP50Ms":85,"reservationP99Ms":410,"serverErrors":3580,
                         "dbConnectionWaits":12,"redisResponseMs":3.25}}
            ]}
            """;
    private static final String AI = """
            {"summary":"<strong>번호표 요청 99건</strong>",
             "phases":[{"from":"14:00:00","to":"14:01:00","situation":"번호표 요청이 몰렸어요."}],
             "bottleneck":{"where":"번호표 발급 API","evidence":["14:00 요청 99건"]},
             "nextActions":["동일 구간을 다시 측정해요."]}
            """;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokenIssuer tokens;
    @MockitoSpyBean(name = "adminReportHttp") Object reportHttp;

    @Test
    void completedDetailReturnsStoredNumbersAndAnalysisWithSeoulTimes() throws Exception {
        long admin = member("ADMIN");
        long id = report("COMPLETED", METRICS, AI, 1);

        var response = detail(admin, id).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("ADMIN_REPORT_DETAIL"))
                .andExpect(jsonPath("$.data.reportId").isString())
                .andExpect(jsonPath("$.data.reportId").value(Long.toString(id)))
                .andExpect(jsonPath("$.data.memo").value("LT-01 1차"))
                .andExpect(jsonPath("$.data.from").value("2026-12-20T14:00:00+09:00"))
                .andExpect(jsonPath("$.data.to").value("2026-12-20T14:01:00+09:00"))
                .andExpect(jsonPath("$.data.createdAt").value("2026-12-20T14:10:00+09:00"))
                .andExpect(jsonPath("$.data.aiStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.metrics.rows[0].values.ticketRequests").value(200000))
                .andExpect(jsonPath("$.data.metrics.rows[0].values.redisResponseMs").value(3.25))
                .andExpect(jsonPath("$.data.ai.summary").value("<strong>번호표 요청 99건</strong>"))
                .andExpect(jsonPath("$.data.ai.phases[0].from").value("14:00:00"))
                .andExpect(jsonPath("$.data.ai.bottleneck.evidence[0]").value("14:00 요청 99건"))
                .andExpect(jsonPath("$.data.ai.nextActions[0]").value("동일 구간을 다시 측정해요."))
                .andExpect(jsonPath("$.data.evidenceMismatch").value(true))
                .andReturn().getResponse();

        var row = JSON.readTree(response.getContentAsString()).path("data").path("metrics").path("rows").get(0);
        assertEquals(JSON.readTree(METRICS).path("rows").get(0), row);
        verifyNoInteractions(reportHttp);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ANALYZING", "FAILED"})
    void incompleteAnalysisHasNullAiAndRetainsStoredMetrics(String status) throws Exception {
        long admin = member("ADMIN");
        long id = report(status, METRICS, AI, 2);

        detail(admin, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.aiStatus").value(status))
                .andExpect(jsonPath("$.data.ai").hasJsonPath())
                .andExpect(jsonPath("$.data.ai").isEmpty())
                .andExpect(jsonPath("$.data.evidenceMismatch").value(false))
                .andExpect(jsonPath("$.data.metrics.rows[0].values.ticketRequests").value(200000));
        verifyNoInteractions(reportHttp);
    }

    @Test
    void backfillsOnlyMissingMetricKeysAndPreservesNullAndZero() throws Exception {
        long admin = member("ADMIN");
        long id = report("COMPLETED", """
                {"rows":[{"from":"2026-12-20T14:00:00+09:00","to":"2026-12-20T14:01:00+09:00",
                          "values":{"reservationSoldOut":0,"ticketRequests":null}}]}
                """, AI, 0);

        var response = detail(admin, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.evidenceMismatch").value(false)).andReturn().getResponse();
        var values = JSON.readTree(response.getContentAsString()).path("data").path("metrics")
                .path("rows").get(0).path("values");
        assertEquals(METRIC_KEYS.size(), values.size());
        for (String key : METRIC_KEYS) {
            var expected = "reservationSoldOut".equals(key) ? JSON.valueToTree(0) : JSON.nullNode();
            assertEquals(expected, values.get(key), key);
        }
    }

    @Test
    void preApi20ReportWithNoStoredMetricsHasAnEmptyTable() throws Exception {
        long admin = member("ADMIN");
        long id = report("ANALYZING", null, null, 0);

        detail(admin, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.metrics.rows").isArray())
                .andExpect(jsonPath("$.data.metrics.rows").isEmpty())
                .andExpect(jsonPath("$.data.ai").hasJsonPath())
                .andExpect(jsonPath("$.data.ai").isEmpty());
    }

    @Test
    void repeatedReadsDoNotChangeTheReportOrCallUpstreams() throws Exception {
        long admin = member("ADMIN");
        long id = report("COMPLETED", METRICS, AI, 0);
        var before = jdbc.sql("SELECT * FROM admin_reports WHERE id = ?").param(id).query().singleRow();

        var first = detail(admin, id).andExpect(status().isOk()).andReturn().getResponse();
        var second = detail(admin, id).andExpect(status().isOk()).andReturn().getResponse();

        assertEquals(first.getContentAsString(), second.getContentAsString());
        assertEquals(before, jdbc.sql("SELECT * FROM admin_reports WHERE id = ?").param(id).query().singleRow());
        verifyNoInteractions(reportHttp);
    }

    @Test
    void roleChangesTakeEffectEvenWhenTheTokenIsReused() throws Exception {
        long admin = member("ADMIN");
        long id = report("COMPLETED", METRICS, AI, 0);
        String bearer = "Bearer " + tokens.issue(admin);
        mvc.perform(get(PATH, id).header("Authorization", bearer)).andExpect(status().isOk());

        jdbc.sql("UPDATE users SET role = 'USER' WHERE id = ?").param(admin).update();

        mvc.perform(get(PATH, id).header("Authorization", bearer)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get(PATH, "bad-id").header("Authorization", bearer)).andExpect(status().isForbidden());
    }

    @Test
    void missingAndInvalidTokensReturnUnauthorized() throws Exception {
        mvc.perform(get(PATH, "bad-id")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get(PATH, Long.MAX_VALUE).header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void validIdWithoutAReportReturnsTheDocumented404() throws Exception {
        detail(member("ADMIN"), Long.MAX_VALUE).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPORT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("찾을 수 없는 리포트예요"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "+1", "not-a-number", "9223372036854775808"})
    void invalidIdReturnsAFieldError(String id) throws Exception {
        detail(member("ADMIN"), id).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("reportId"));
    }

    @Test
    void disabledWorkerLeavesAFailedReportUntouchedAndReturns503() throws Exception {
        long admin = member("ADMIN");
        long id = report("FAILED", METRICS, null, 0);
        var before = jdbc.sql("SELECT * FROM admin_reports WHERE id = ?").param(id).query().singleRow();

        mvc.perform(post("/api/admin/reports/{reportId}/ai-analysis", id)
                        .header("Authorization", "Bearer " + tokens.issue(admin)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("SERVICE_BUSY"));

        assertEquals(before, jdbc.sql("SELECT * FROM admin_reports WHERE id = ?").param(id).query().singleRow());
        verifyNoInteractions(reportHttp);
    }

    @Test
    void adminOpenApiDocumentsTheDetailAndItsBearerRequirement() throws Exception {
        mvc.perform(get("/v3/api-docs/admin")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/admin/reports/{reportId}'].get.security[0].bearerAuth").isArray())
                .andExpect(jsonPath("$.paths['/api/admin/reports/{reportId}'].get.responses['404']").exists());
    }

    private ResultActions detail(long memberId, Object id) throws Exception {
        return mvc.perform(get(PATH, id).header("Authorization", "Bearer " + tokens.issue(memberId)));
    }

    private long member(String role) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO users (email, password_hash, name, birth_date, gender, phone, role)
                VALUES (?, 'fixture', 'Report Detail', '2000-01-01', 'UNDISCLOSED', '01000000000', ?)
                """).param("api21-" + UUID.randomUUID() + "@example.test").param(role).update(key, "id");
        return key.getKey().longValue();
    }

    private long report(String status, String metrics, String ai, int mismatchCount) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO admin_reports
                    (memo, range_start, range_end, created_at, ai_status, metrics_json, ai_json, evidence_mismatch_count)
                VALUES ('LT-01 1차', '2026-12-20 05:00:00', '2026-12-20 05:01:00', '2026-12-20 05:10:00', ?, ?, ?, ?)
                """).param(status).param(metrics).param(ai).param(mismatchCount).update(key, "id");
        return key.getKey().longValue();
    }
}
