package com.popeye.backend.report;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import com.popeye.backend.report.AdminReportListResponse.Data;
import com.popeye.backend.report.AdminReportListResponse.Item;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class AdminReportListService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JdbcClient jdbc;

    AdminReportListService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean isAdmin(long memberId) {
        return jdbc.sql("SELECT role FROM users WHERE id = ?")
                .param(memberId).query(String.class).optional().filter("ADMIN"::equals).isPresent();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminReportListResponse findPage(int page, int size) {
        long totalElements = jdbc.sql("SELECT COUNT(*) FROM admin_reports").query(Long.class).single();
        long totalPages = Math.ceilDiv(totalElements, size);
        List<Item> items = page >= totalPages ? List.of() : jdbc.sql("""
                        SELECT id, memo, range_start, range_end, created_at, ai_status
                        FROM admin_reports
                        ORDER BY created_at DESC, id DESC
                        LIMIT ? OFFSET ?
                        """)
                .params(size, (long) page * size)
                .query((row, index) -> new Item(Long.toString(row.getLong("id")), row.getString("memo"),
                        seoulTime(row, "range_start"), seoulTime(row, "range_end"), seoulTime(row, "created_at"),
                        AiStatus.valueOf(row.getString("ai_status"))))
                .list();
        return new AdminReportListResponse("ADMIN_REPORT_LIST",
                new Data(items, page, size, totalElements, totalPages, (long) page + 1 < totalPages));
    }

    private static OffsetDateTime seoulTime(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class).atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(SEOUL).toOffsetDateTime();
    }
}
