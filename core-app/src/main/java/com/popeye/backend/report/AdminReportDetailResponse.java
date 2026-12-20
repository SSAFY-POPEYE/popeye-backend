package com.popeye.backend.report;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import io.swagger.v3.oas.annotations.media.Schema;

public record AdminReportDetailResponse(@Schema(example = "ADMIN_REPORT_DETAIL") String code, Data data) {
    @Schema(name = "AdminReportDetailData")
    public record Data(@Schema(example = "7001") String reportId,
                       @JsonInclude(JsonInclude.Include.ALWAYS) String memo,
                       OffsetDateTime from, OffsetDateTime to, OffsetDateTime createdAt,
                       AiStatus aiStatus, AdminReportMetricsTable metrics,
                       @JsonInclude(JsonInclude.Include.ALWAYS)
                       @Schema(description = "COMPLETED 상태에서 제공하는 AI 해석", nullable = true) Analysis ai,
                       boolean evidenceMismatch) {}

    @Schema(name = "AdminReportAnalysis")
    public record Analysis(String summary, List<Phase> phases, Bottleneck bottleneck, List<String> nextActions) {}

    @Schema(name = "AdminReportAnalysisPhase")
    public record Phase(@Schema(example = "14:00:00") String from,
                        @Schema(example = "14:01:00") String to, String situation) {}

    @Schema(name = "AdminReportAnalysisBottleneck")
    public record Bottleneck(String where, List<String> evidence) {}
}
