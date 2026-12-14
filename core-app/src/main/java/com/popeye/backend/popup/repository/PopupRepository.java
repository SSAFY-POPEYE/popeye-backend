package com.popeye.backend.popup.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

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
                        fromEpochSeconds(row.getBigDecimal("opens_at_epoch"))))
                .list();
    }

    public Optional<DetailRow> findPublicDetail(long popupId, Instant now) {
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.description, p.operation_start_date, p.operation_ends_at,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch, p.max_companions
                FROM popups p
                WHERE p.id = :popupId AND p.visibility = 'ENABLED' AND p.operation_ends_at > :now
                """)
                .param("popupId", popupId)
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((row, rowNumber) -> new DetailRow(
                        row.getLong("id"), row.getString("name"), row.getString("location"),
                        row.getString("description"), row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        fromEpochSeconds(row.getBigDecimal("opens_at_epoch")), row.getInt("max_companions")))
                .optional();
    }

    public List<SlotRow> findSlots(long popupId) {
        return jdbc.sql("""
                SELECT s.id, UNIX_TIMESTAMP(s.starts_at) AS starts_at_epoch,
                       UNIX_TIMESTAMP(s.ends_at) AS ends_at_epoch, s.booked_count < s.capacity AS has_capacity
                FROM popup_slots s
                WHERE s.popup_id = :popupId
                ORDER BY s.starts_at, s.id
                """)
                .param("popupId", popupId)
                .query((row, rowNumber) -> new SlotRow(row.getLong("id"),
                        fromEpochSeconds(row.getBigDecimal("starts_at_epoch")),
                        fromEpochSeconds(row.getBigDecimal("ends_at_epoch")), row.getBoolean("has_capacity")))
                .list();
    }

    private static Instant fromEpochSeconds(BigDecimal epochSeconds) {
        return Instant.EPOCH.plus(epochSeconds.movePointRight(6).longValueExact(), ChronoUnit.MICROS);
    }

    public record DetailRow(long popupId, String name, String location, String description, LocalDate startDate,
                            Instant endsAt, Instant opensAt, int maxCompanions) {}

    public record SlotRow(long slotId, Instant startsAt, Instant endsAt, boolean hasCapacity) {}

    public record PopupRow(long popupId, String name, String place, LocalDate startDate, Instant endsAt,
                           String status, Instant openAt) {
    }
}
