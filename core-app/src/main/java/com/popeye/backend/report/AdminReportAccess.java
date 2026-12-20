package com.popeye.backend.report;

import java.util.List;

import com.popeye.backend.common.ApiErrorResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class AdminReportAccess {
    static final ApiErrorResponse FORBIDDEN = new ApiErrorResponse("FORBIDDEN", "찾을 수 없는 페이지예요", List.of());

    private final JdbcClient jdbc;

    AdminReportAccess(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean isAdmin(long memberId) {
        return jdbc.sql("SELECT role FROM users WHERE id = ?")
                .param(memberId).query(String.class).optional().filter("ADMIN"::equals).isPresent();
    }
}
