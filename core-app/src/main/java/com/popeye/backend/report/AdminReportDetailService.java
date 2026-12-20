package com.popeye.backend.report;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import com.popeye.backend.report.AdminReportDetailResponse.Analysis;
import com.popeye.backend.report.AdminReportDetailResponse.Data;
import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import static com.popeye.backend.report.AdminReportTimes.seoulTime;

@Service
class AdminReportDetailService {
    private static final AdminReportMetricsTable EMPTY_METRICS = new AdminReportMetricsTable(List.of());

    private final JdbcClient jdbc;
    private final JsonMapper json;

    AdminReportDetailService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Optional<AdminReportDetailResponse> find(long id) {
        return jdbc.sql("""
                SELECT id, memo, range_start, range_end, created_at, ai_status,
                       metrics_json, ai_json, evidence_mismatch_count
                FROM admin_reports
                WHERE id = ?
                """).param(id).query(this::readDetail).optional();
    }

    private AdminReportDetailResponse readDetail(ResultSet row, int rowNumber) throws SQLException {
        AiStatus status = AiStatus.valueOf(row.getString("ai_status"));
        String metricsJson = row.getString("metrics_json");
        AdminReportMetricsTable metrics = metricsJson == null ? EMPTY_METRICS
                : json.readValue(metricsJson, AdminReportMetricsTable.class);
        String analysisJson = row.getString("ai_json");
        Analysis analysis = status == AiStatus.COMPLETED && analysisJson != null
                ? json.readValue(analysisJson, Analysis.class) : null;
        boolean evidenceMismatch = analysis != null && row.getInt("evidence_mismatch_count") > 0;

        return new AdminReportDetailResponse("ADMIN_REPORT_DETAIL",
                new Data(Long.toString(row.getLong("id")), row.getString("memo"), seoulTime(row, "range_start"),
                        seoulTime(row, "range_end"), seoulTime(row, "created_at"), status, metrics, analysis,
                        evidenceMismatch));
    }
}
