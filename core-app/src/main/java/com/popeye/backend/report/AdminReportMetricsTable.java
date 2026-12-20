package com.popeye.backend.report;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

public record AdminReportMetricsTable(@Schema(description = "서버가 집계한 시각 구간별 지표, 최대 60줄") List<Row> rows) {
    static final List<String> KEYS = List.of("ticketRequests", "ticketSucceeded", "ticketRejected",
            "ticketP50Ms", "ticketP99Ms", "queueWaiting", "currentEntryNumber", "reservationRequests",
            "reservationSucceeded", "reservationSoldOut", "reservationP50Ms", "reservationP99Ms", "serverErrors",
            "dbConnectionWaits", "redisResponseMs");

    public AdminReportMetricsTable {
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    @Schema(name = "AdminReportMetricsRow")
    public record Row(@Schema(format = "date-time") String from, @Schema(format = "date-time") String to,
                      @JsonInclude(content = JsonInclude.Include.ALWAYS) Map<String, BigDecimal> values) {

        public Row {
            var normalized = new LinkedHashMap<String, BigDecimal>();
            for (String key : KEYS) {
                normalized.put(key, values == null ? null : values.get(key));
            }
            values = normalized;
        }
    }
}
