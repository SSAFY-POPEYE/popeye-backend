package com.popeye.backend.report;

import java.time.OffsetDateTime;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

public record AdminReportListResponse(@Schema(example = "ADMIN_REPORT_LIST") String code, Data data) {
    @Schema(name = "AdminReportListData")
    public record Data(List<Item> items, int page, int size, long totalElements, long totalPages, boolean hasNext) {}

    @Schema(name = "AdminReportListItem")
    public record Item(@Schema(example = "7001") String reportId, String memo,
                       OffsetDateTime from, OffsetDateTime to, OffsetDateTime createdAt, AiStatus aiStatus) {}

    public enum AiStatus { ANALYZING, COMPLETED, FAILED }
}
