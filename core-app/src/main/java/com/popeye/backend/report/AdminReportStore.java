package com.popeye.backend.report;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class AdminReportStore {
    private final JdbcClient jdbc;

    AdminReportStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Claim claim(long adminId, AdminReportCreateRequest request) {
        String key = request.key().toString();
        String token = UUID.randomUUID().toString();
        LocalDateTime from = utc(request.from());
        LocalDateTime to = utc(request.to());
        jdbc.sql("""
                INSERT INTO admin_report_requests
                    (admin_id, request_key, range_start, range_end, memo, claim_token, claim_until, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6) + INTERVAL 30 SECOND, UTC_TIMESTAMP(6) + INTERVAL 24 HOUR)
                ON DUPLICATE KEY UPDATE admin_id = admin_id
                """).params(adminId, key, from, to, request.memo(), token).update();

        RequestRow previous = jdbc.sql("""
                SELECT range_start, range_end, memo, claim_token, claim_until > UTC_TIMESTAMP(6) AS in_progress,
                    expires_at <= UTC_TIMESTAMP(6) AS expired, report_id
                FROM admin_report_requests
                WHERE admin_id = ? AND request_key = ?
                FOR UPDATE
                """).params(adminId, key).query((row, index) -> new RequestRow(
                        row.getObject("range_start", LocalDateTime.class), row.getObject("range_end", LocalDateTime.class),
                        row.getString("memo"), row.getString("claim_token"), row.getBoolean("in_progress"),
                        row.getBoolean("expired"), row.getObject("report_id", Long.class))).single();

        if (token.equals(previous.token())) return new Claimed(token);
        if (!previous.expired()) {
            if (!from.equals(previous.from()) || !to.equals(previous.to()) || !request.memo().equals(previous.memo())) {
                return Conflict.REUSED;
            }
            if (previous.reportId() != null) {
                String status = jdbc.sql("SELECT ai_status FROM admin_reports WHERE id = ?")
                        .param(previous.reportId()).query(String.class).single();
                return new Replay(previous.reportId(), AiStatus.valueOf(status));
            }
            if (previous.inProgress()) return Conflict.IN_PROGRESS;
        }

        jdbc.sql("""
                UPDATE admin_report_requests
                SET range_start = ?, range_end = ?, memo = ?, claim_token = ?, report_id = NULL,
                    claim_until = UTC_TIMESTAMP(6) + INTERVAL 30 SECOND, expires_at = UTC_TIMESTAMP(6) + INTERVAL 24 HOUR
                WHERE admin_id = ? AND request_key = ?
                """).params(from, to, request.memo(), token, adminId, key).update();
        return new Claimed(token);
    }

    @Transactional
    public Optional<Long> create(long adminId, AdminReportCreateRequest request, String token, String metrics) {
        String key = request.key().toString();
        boolean owned = jdbc.sql("""
                SELECT claim_token FROM admin_report_requests
                WHERE admin_id = ? AND request_key = ? AND claim_token = ?
                FOR UPDATE
                """).params(adminId, key, token).query(String.class).optional().isPresent();
        if (!owned) return Optional.empty();

        var id = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO admin_reports
                    (memo, range_start, range_end, created_at, ai_status, metrics_json, analysis_ready_at)
                VALUES (?, ?, ?, UTC_TIMESTAMP(6), 'ANALYZING', ?, UTC_TIMESTAMP(6) + INTERVAL 10 SECOND)
                """).params(request.memo(), utc(request.from()), utc(request.to()), metrics).update(id, "id");
        long reportId = id.getKey().longValue();
        jdbc.sql("""
                UPDATE admin_report_requests
                SET report_id = ?, claim_token = NULL, claim_until = NULL,
                    expires_at = UTC_TIMESTAMP(6) + INTERVAL 24 HOUR
                WHERE admin_id = ? AND request_key = ?
                """).params(reportId, adminId, key).update();
        return Optional.of(reportId);
    }

    void release(long adminId, UUID key, String token) {
        jdbc.sql("""
                UPDATE admin_report_requests SET claim_token = NULL, claim_until = NULL
                WHERE admin_id = ? AND request_key = ? AND claim_token = ?
                """).params(adminId, key.toString(), token).update();
    }

    @Transactional
    public Reanalysis enqueueReanalysis(long reportId, boolean workerConfigured) {
        var report = jdbc.sql("""
                SELECT ai_status, JSON_TYPE(JSON_EXTRACT(metrics_json, '$.rows')) = 'ARRAY'
                    AND JSON_LENGTH(metrics_json, '$.rows') > 0 AS has_metrics
                FROM admin_reports
                WHERE id = ?
                FOR UPDATE
                """).param(reportId).query((row, index) -> new ReanalysisTarget(
                        AiStatus.valueOf(row.getString("ai_status")), row.getBoolean("has_metrics"))).optional();
        if (report.isEmpty()) return Reanalysis.NOT_FOUND;
        var target = report.get();
        if (target.status() == AiStatus.ANALYZING) return Reanalysis.ALREADY_ANALYZING;
        if (!target.hasMetrics()) return Reanalysis.NO_METRICS;
        if (!workerConfigured) return Reanalysis.WORKER_UNAVAILABLE;

        jdbc.sql("""
                UPDATE admin_reports
                SET ai_status = 'ANALYZING', ai_json = NULL, evidence_mismatch_count = 0,
                    analysis_token = NULL, analysis_lease_until = NULL,
                    analysis_ready_at = UTC_TIMESTAMP(6) + INTERVAL 10 SECOND
                WHERE id = ?
                """).param(reportId).update();
        return Reanalysis.ENQUEUED;
    }

    void markAnalysisReady(long reportId) {
        jdbc.sql("""
                UPDATE admin_reports SET analysis_ready_at = LEAST(analysis_ready_at, UTC_TIMESTAMP(6))
                WHERE id = ? AND ai_status = 'ANALYZING' AND analysis_token IS NULL
                """).param(reportId).update();
    }

    @Transactional
    public Optional<AnalysisJob> nextAnalysis() {
        var job = jdbc.sql("""
                SELECT id, memo, metrics_json FROM admin_reports
                WHERE ai_status = 'ANALYZING' AND analysis_ready_at <= UTC_TIMESTAMP(6) AND analysis_token IS NULL
                ORDER BY analysis_ready_at, id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query((row, index) -> new AnalysisJob(row.getLong("id"), row.getString("memo"),
                        row.getString("metrics_json"), UUID.randomUUID().toString())).optional();
        job.ifPresent(value -> jdbc.sql("""
                UPDATE admin_reports SET analysis_token = ?, analysis_lease_until = UTC_TIMESTAMP(6) + INTERVAL 75 SECOND
                WHERE id = ?
                """).params(value.token(), value.id()).update());
        return job;
    }

    void finishAnalysis(AnalysisJob job, String result, int mismatchCount) {
        jdbc.sql("""
                UPDATE admin_reports
                SET ai_status = ?, ai_json = ?, evidence_mismatch_count = ?,
                    analysis_ready_at = NULL, analysis_token = NULL, analysis_lease_until = NULL
                WHERE id = ? AND ai_status = 'ANALYZING' AND analysis_token = ?
                """).param(result == null ? "FAILED" : "COMPLETED").param(result).param(mismatchCount)
                .param(job.id()).param(job.token()).update();
    }

    int failInterruptedAnalyses() {
        return jdbc.sql("""
                UPDATE admin_reports
                SET ai_status = 'FAILED', analysis_ready_at = NULL, analysis_token = NULL, analysis_lease_until = NULL
                WHERE ai_status = 'ANALYZING' AND analysis_lease_until <= UTC_TIMESTAMP(6)
                """).update();
    }

    void purgeExpiredRequests() {
        jdbc.sql("DELETE FROM admin_report_requests WHERE expires_at <= UTC_TIMESTAMP(6) LIMIT 1000").update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    sealed interface Claim permits Claimed, Replay, Conflict {}
    record Claimed(String token) implements Claim {}
    record Replay(long reportId, AiStatus status) implements Claim {}
    enum Conflict implements Claim { REUSED, IN_PROGRESS }

    enum Reanalysis { ENQUEUED, ALREADY_ANALYZING, NOT_FOUND, NO_METRICS, WORKER_UNAVAILABLE }

    private record ReanalysisTarget(AiStatus status, boolean hasMetrics) {}

    record AnalysisJob(long id, String memo, String metrics, String token) {}

    private record RequestRow(LocalDateTime from, LocalDateTime to, String memo, String token,
                              boolean inProgress, boolean expired, Long reportId) {}
}
