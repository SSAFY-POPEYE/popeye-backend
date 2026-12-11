package com.popeye.backend.popup.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.popeye.backend.popup.dto.PopupSummaryResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PopupRepository {

    private final JdbcClient jdbc;

    public PopupRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long countVisible(LocalDateTime now) {
        return jdbc.sql("""
                SELECT COUNT(*)
                FROM popups
                WHERE status = 'ENABLED' AND operation_ends_at > :now
                """)
                .param("now", now)
                .query(Long.class)
                .single();
    }

    public List<PopupSummaryResponse> findVisible(LocalDateTime now, int size, long offset, ZoneId displayZone) {
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.operation_start_date, p.operation_end_date,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch,
                       CASE
                           WHEN p.booking_opens_at > CURRENT_TIMESTAMP(6) THEN 'SCHEDULED'
                           WHEN EXISTS (
                               SELECT 1 FROM popup_slots s
                               WHERE s.popup_id = p.id
                                 AND s.ends_at > CURRENT_TIMESTAMP(6)
                                 AND s.booked_count < s.capacity
                           ) THEN 'OPEN'
                           ELSE 'SOLD_OUT'
                       END AS booking_status
                FROM popups p
                WHERE p.status = 'ENABLED' AND p.operation_ends_at > :now
                ORDER BY p.booking_opens_at ASC, p.id ASC
                LIMIT :size OFFSET :offset
                """)
                .param("now", now)
                .param("size", size)
                .param("offset", offset)
                .query((row, rowNumber) -> new PopupSummaryResponse(
                        row.getLong("id"),
                        row.getString("name"),
                        row.getString("location"),
                        row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_end_date", LocalDate.class),
                        row.getString("booking_status"),
                        Instant.EPOCH.plus(row.getBigDecimal("opens_at_epoch").movePointRight(6).longValueExact(),
                                        ChronoUnit.MICROS)
                                .atZone(displayZone).toOffsetDateTime()))
                .list();
    }
}
