package com.popeye.backend.report;

import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import io.swagger.v3.oas.annotations.media.Schema;

public record AdminReportReanalysisResponse(@Schema(example = "ADMIN_REPORT_AI_STARTED") String code, Data data) {
    @Schema(name = "AdminReportReanalysisData")
    public record Data(@Schema(example = "7001") String reportId,
                       @Schema(example = "ANALYZING") AiStatus aiStatus) {}
}
