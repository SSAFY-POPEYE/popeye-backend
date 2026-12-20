package com.popeye.backend.member;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminReportListApiTests {
    private static final String URL = "/api/admin/reports";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokenIssuer tokens;

    @Test
    void unauthenticatedRequestsReturn401() throws Exception {
        mvc.perform(get(URL))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get(URL).header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void regularMembersAreForbiddenBeforePaginationIsValidated() throws Exception {
        long user = member("USER");

        mvc.perform(reportList(user).param("size", "0"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("찾을 수 없는 페이지예요"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void roleChangesTakeEffectForTheSameTokenOnTheNextRequest() throws Exception {
        long admin = member("ADMIN");
        String token = tokens.issue(admin);

        mvc.perform(get(URL).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        jdbc.sql("UPDATE users SET role = 'USER' WHERE id = ?").param(admin).update();

        mvc.perform(get(URL).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void emptyListUsesDefaultPagination() throws Exception {
        long admin = member("ADMIN");

        mvc.perform(reportList(admin))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("ADMIN_REPORT_LIST"))
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.totalElements").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @ParameterizedTest
    @CsvSource({"page,-1", "page,2147483648", "page,invalid", "size,0", "size,101", "size,1.5"})
    void invalidPaginationReturnsAFieldError(String field, String value) throws Exception {
        long admin = member("ADMIN");

        mvc.perform(reportList(admin).param(field, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field))
                .andExpect(jsonPath("$.fieldErrors[0].reason").isNotEmpty());
    }

    @Test
    void returnsAllStatusesInStableNewestFirstOrderAcrossPages() throws Exception {
        long admin = member("ADMIN");
        long completed = report("COMPLETED", "2026-12-20 05:09:00");
        long failed = report("FAILED", "2026-12-20 05:08:00");
        long analyzing = report("ANALYZING", "2026-12-20 05:09:00");

        mvc.perform(reportList(admin).param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].reportId").value(Long.toString(analyzing)))
                .andExpect(jsonPath("$.data.items[0].memo").value("LT-01 1차"))
                .andExpect(jsonPath("$.data.items[0].from").value("2026-12-20T14:00:00+09:00"))
                .andExpect(jsonPath("$.data.items[0].to").value("2026-12-20T14:05:00+09:00"))
                .andExpect(jsonPath("$.data.items[0].createdAt").value("2026-12-20T14:09:00+09:00"))
                .andExpect(jsonPath("$.data.items[0].aiStatus").value("ANALYZING"))
                .andExpect(jsonPath("$.data.items[1].reportId").value(Long.toString(completed)))
                .andExpect(jsonPath("$.data.items[1].aiStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(true));

        mvc.perform(reportList(admin).param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].reportId").value(Long.toString(failed)))
                .andExpect(jsonPath("$.data.items[0].aiStatus").value("FAILED"))
                .andExpect(jsonPath("$.data.hasNext").value(false));

        mvc.perform(reportList(admin).param("page", "2147483647").param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    private MockHttpServletRequestBuilder reportList(long memberId) {
        return get(URL).header("Authorization", "Bearer " + tokens.issue(memberId));
    }

    private long member(String role) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO users (email, password_hash, name, birth_date, gender, phone, role)
                VALUES (?, 'fixture', 'Report API', '2000-01-01', 'UNDISCLOSED', '01000000000', ?)
                """).param("api19-" + UUID.randomUUID() + "@example.test").param(role).update(key, "id");
        return key.getKey().longValue();
    }

    private long report(String status, String createdAt) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO admin_reports (memo, range_start, range_end, created_at, ai_status)
                VALUES ('LT-01 1차', '2026-12-20 05:00:00', '2026-12-20 05:05:00', ?, ?)
                """).param(createdAt).param(status).update(key, "id");
        return key.getKey().longValue();
    }
}
