package com.popeye.backend.report;

import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import io.swagger.v3.oas.annotations.media.Schema;

public record AdminReportCreateResponse(@Schema(example = "ADMIN_REPORT_CREATED") String code, Data data) {
    @Schema(name = "AdminReportCreateData")
    public record Data(@Schema(example = "7001") String reportId, AiStatus aiStatus) {}

    static AdminReportCreateResponse of(long id, AiStatus status) {
        return new AdminReportCreateResponse("ADMIN_REPORT_CREATED", new Data(Long.toString(id), status));
    }
}
