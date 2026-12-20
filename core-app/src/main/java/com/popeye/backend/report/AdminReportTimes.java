package com.popeye.backend.report;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

final class AdminReportTimes {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private AdminReportTimes() {}

    static OffsetDateTime seoulTime(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class).atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(SEOUL).toOffsetDateTime();
    }
}
