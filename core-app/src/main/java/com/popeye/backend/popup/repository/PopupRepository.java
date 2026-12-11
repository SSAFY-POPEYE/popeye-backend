package com.popeye.backend.popup.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PopupRepository {

    private static final String VISIBLE_POPUP = """
            p.visibility = 'ENABLED' AND p.operation_ends_at > :now
            AND EXISTS (SELECT 1 FROM popup_slots s WHERE s.popup_id = p.id)
            """;

    private final JdbcClient jdbc;

    public PopupRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long countVisible(Instant now) {
        return jdbc.sql("""
                SELECT COUNT(*)
                FROM popups p
                WHERE %s
                """.formatted(VISIBLE_POPUP))
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query(Long.class)
                .single();
    }

    public List<PopupRow> findVisible(Instant now, int size, long offset) {
        // SQL TIMESTAMP columns use epoch seconds; the popup end column is a UTC DATETIME.
        BigDecimal nowEpoch = BigDecimal.valueOf(now.getEpochSecond()).add(BigDecimal.valueOf(now.getNano(), 9));
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.operation_start_date, p.operation_ends_at,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch,
                       CASE
                           WHEN UNIX_TIMESTAMP(p.booking_opens_at) > :nowEpoch THEN 'SCHEDULED'
                           WHEN EXISTS (
                               SELECT 1 FROM popup_slots s
                               WHERE s.popup_id = p.id
                                 AND UNIX_TIMESTAMP(s.starts_at) > :nowEpoch
                                 AND s.booked_count < s.capacity
                           ) THEN 'OPEN'
                           ELSE 'SOLD_OUT'
                       END AS booking_status
                FROM popups p
                WHERE %s
                ORDER BY p.booking_opens_at ASC, p.id ASC
                LIMIT :size OFFSET :offset
                """.formatted(VISIBLE_POPUP))
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("nowEpoch", nowEpoch)
                .param("size", size)
                .param("offset", offset)
                .query((row, rowNumber) -> new PopupRow(
                        row.getLong("id"),
                        row.getString("name"),
                        row.getString("location"),
                        row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        row.getString("booking_status"),
                        Instant.EPOCH.plus(row.getBigDecimal("opens_at_epoch").movePointRight(6).longValueExact(),
                                ChronoUnit.MICROS)))
                .list();
    }

    public record PopupRow(long popupId, String name, String place, LocalDate startDate, Instant endsAt,
                           String status, Instant openAt) {
    }
}
