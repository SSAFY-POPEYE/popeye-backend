package com.popeye.backend.popup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PopupListQuery {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JdbcClient jdbc;

    PopupListQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public PopupPage findPage(int page, int size) {
        LocalDate today = LocalDate.now(SEOUL);
        long total = jdbc.sql("""
                SELECT COUNT(*)
                FROM popups
                WHERE operation_end_date >= :today
                """)
                .param("today", today)
                .query(Long.class)
                .single();

        long totalPages = Math.ceilDiv(total, size);
        if (page >= totalPages) {
            return new PopupPage(List.of(), page, size, totalPages);
        }

        List<PopupSummary> content = jdbc.sql("""
                SELECT p.id, p.name, p.location, p.operation_start_date, p.operation_end_date,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch,
                       CASE
                           WHEN p.booking_opens_at > CURRENT_TIMESTAMP(6) THEN 'SCHEDULED'
                           WHEN EXISTS (
                               SELECT 1 FROM popup_slots s
                               WHERE s.popup_id = p.id AND s.booked_count < s.capacity
                           ) THEN 'OPEN'
                           ELSE 'SOLD_OUT'
                       END AS booking_status
                FROM popups p
                WHERE p.operation_end_date >= :today
                ORDER BY p.booking_opens_at ASC, p.id ASC
                LIMIT :size OFFSET :offset
                """)
                .param("today", today)
                .param("size", size)
                .param("offset", (long) page * size)
                .query((row, rowNumber) -> new PopupSummary(
                        row.getLong("id"),
                        row.getString("name"),
                        row.getString("location"),
                        row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_end_date", LocalDate.class),
                        row.getString("booking_status"),
                        Instant.EPOCH.plus(row.getBigDecimal("opens_at_epoch").movePointRight(6).longValueExact(),
                                        ChronoUnit.MICROS)
                                .atZone(SEOUL).toOffsetDateTime()))
                .list();

        return new PopupPage(content, page, size, totalPages);
    }

    record PopupPage(List<PopupSummary> content, int page, int size, long totalPages) {}

    record PopupSummary(long popupId, String name, String place, LocalDate startDate,
                        LocalDate endDate, String status, OffsetDateTime openAt) {}
}
