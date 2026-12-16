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
            """;

    // Use epoch microseconds to compare the slot TIMESTAMP with the UTC popup DATETIME.
    private static final String ELIGIBLE_SLOT = """
            UNIX_TIMESTAMP(s.starts_at) > :nowEpoch
            AND UNIX_TIMESTAMP(s.ends_at) * 1000000
                <= TIMESTAMPDIFF(MICROSECOND, '1970-01-01 00:00:00', p.operation_ends_at)
            """;
    private static final String HAS_CAPACITY = "s.booked_count < s.capacity";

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
        BigDecimal nowEpoch = epochSeconds(now);
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.operation_start_date, p.operation_ends_at,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch,
                       EXISTS (
                           SELECT 1 FROM popup_slots s
                           WHERE s.popup_id = p.id
                             AND (%s)
                             AND %s
                       ) AS has_available_slot
                FROM popups p
                WHERE %s
                ORDER BY p.booking_opens_at ASC, p.id ASC
                LIMIT :size OFFSET :offset
                """.formatted(ELIGIBLE_SLOT, HAS_CAPACITY, VISIBLE_POPUP))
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
                        fromEpochSeconds(row.getBigDecimal("opens_at_epoch")),
                        row.getBoolean("has_available_slot")))
                .list();
    }

    public long countOwned(long memberId) {
        return jdbc.sql("SELECT COUNT(*) FROM popups WHERE owner_id = :memberId")
                .param("memberId", memberId)
                .query(Long.class)
                .single();
    }

    public List<OwnedPopupRow> findOwned(long memberId, Instant now, int size, long offset) {
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.operation_start_date, p.operation_ends_at,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch,
                       UNIX_TIMESTAMP(p.created_at) AS created_at_epoch,
                       EXISTS (
                           SELECT 1 FROM popup_slots s
                           WHERE s.popup_id = p.id
                             AND (%s)
                             AND %s
                       ) AS has_available_slot
                FROM popups p
                WHERE p.owner_id = :memberId
                ORDER BY p.created_at DESC, p.id DESC
                LIMIT :size OFFSET :offset
                """.formatted(ELIGIBLE_SLOT, HAS_CAPACITY))
                .param("memberId", memberId)
                .param("nowEpoch", epochSeconds(now))
                .param("size", size)
                .param("offset", offset)
                .query((row, rowNumber) -> new OwnedPopupRow(
                        row.getLong("id"), row.getString("name"), row.getString("location"),
                        row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        fromEpochSeconds(row.getBigDecimal("opens_at_epoch")),
                        row.getBoolean("has_available_slot"),
                        fromEpochSeconds(row.getBigDecimal("created_at_epoch"))))
                .list();
    }

    public Optional<OwnedDetailRow> findOwnedDetail(long memberId, long popupId) {
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.description, p.operation_start_date, p.operation_ends_at,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch, p.max_companions,
                       UNIX_TIMESTAMP(p.created_at) AS created_at_epoch
                FROM popups p
                WHERE p.id = :popupId AND p.owner_id = :memberId
                """)
                .param("popupId", popupId).param("memberId", memberId)
                .query((row, index) -> new OwnedDetailRow(
                        row.getLong("id"), row.getString("name"), row.getString("location"),
                        row.getString("description"), row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        fromEpochSeconds(row.getBigDecimal("opens_at_epoch")), row.getInt("max_companions"),
                        fromEpochSeconds(row.getBigDecimal("created_at_epoch"))))
                .optional();
    }

    public List<OwnedSlotRow> findOwnedSlots(long memberId, long popupId, Instant now) {
        return jdbc.sql("""
                SELECT s.id, UNIX_TIMESTAMP(s.starts_at) AS starts_at_epoch,
                       UNIX_TIMESTAMP(s.ends_at) AS ends_at_epoch, s.capacity,
                       ((%s) AND %s) AS available
                FROM popup_slots s
                JOIN popups p ON p.id = s.popup_id
                WHERE p.id = :popupId AND p.owner_id = :memberId
                ORDER BY s.starts_at, s.id
                """.formatted(ELIGIBLE_SLOT, HAS_CAPACITY))
                .param("popupId", popupId).param("memberId", memberId).param("nowEpoch", epochSeconds(now))
                .query((row, index) -> new OwnedSlotRow(row.getLong("id"),
                        fromEpochSeconds(row.getBigDecimal("starts_at_epoch")),
                        fromEpochSeconds(row.getBigDecimal("ends_at_epoch")), row.getInt("capacity"),
                        row.getBoolean("available")))
                .list();
    }

    public Optional<DetailRow> findPublicDetail(long popupId, Instant now) {
        return jdbc.sql("""
                SELECT p.id, p.name, p.location, p.description, p.operation_start_date, p.operation_ends_at,
                       UNIX_TIMESTAMP(p.booking_opens_at) AS opens_at_epoch, p.max_companions
                FROM popups p
                WHERE p.id = :popupId AND %s
                """.formatted(VISIBLE_POPUP))
                .param("popupId", popupId)
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((row, rowNumber) -> new DetailRow(
                        row.getLong("id"), row.getString("name"), row.getString("location"),
                        row.getString("description"), row.getObject("operation_start_date", LocalDate.class),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        fromEpochSeconds(row.getBigDecimal("opens_at_epoch")), row.getInt("max_companions")))
                .optional();
    }

    public List<SlotRow> findSlots(long popupId, Instant now) {
        return jdbc.sql("""
                SELECT s.id, UNIX_TIMESTAMP(s.starts_at) AS starts_at_epoch,
                       UNIX_TIMESTAMP(s.ends_at) AS ends_at_epoch, ((%s) AND %s) AS available
                FROM popup_slots s
                JOIN popups p ON p.id = s.popup_id
                WHERE s.popup_id = :popupId
                ORDER BY s.starts_at, s.id
                """.formatted(ELIGIBLE_SLOT, HAS_CAPACITY))
                .param("popupId", popupId)
                .param("nowEpoch", epochSeconds(now))
                .query((row, rowNumber) -> new SlotRow(row.getLong("id"),
                        fromEpochSeconds(row.getBigDecimal("starts_at_epoch")),
                        fromEpochSeconds(row.getBigDecimal("ends_at_epoch")), row.getBoolean("available")))
                .list();
    }

    public List<BookableSlotRow> findBookableSlots(long popupId, Instant now) {
        return jdbc.sql("""
                SELECT s.id, UNIX_TIMESTAMP(s.starts_at) AS starts_at_epoch,
                       UNIX_TIMESTAMP(s.ends_at) AS ends_at_epoch, s.capacity - s.booked_count AS remaining_capacity
                FROM popup_slots s
                JOIN popups p ON p.id = s.popup_id
                WHERE s.popup_id = :popupId
                  AND (%s)
                ORDER BY s.starts_at, s.id
                """.formatted(ELIGIBLE_SLOT))
                .param("popupId", popupId)
                .param("nowEpoch", epochSeconds(now))
                .query((row, rowNumber) -> new BookableSlotRow(row.getLong("id"),
                        fromEpochSeconds(row.getBigDecimal("starts_at_epoch")),
                        fromEpochSeconds(row.getBigDecimal("ends_at_epoch")), row.getInt("remaining_capacity")))
                .list();
    }


    public Optional<ReservationSlot> lockReservationSlot(long popupId, long slotId, Instant now) {
        return jdbc.sql("""
                SELECT ((%s) AND %s) AS available
                FROM popup_slots s
                JOIN popups p ON p.id = s.popup_id
                WHERE s.popup_id = :popupId AND s.id = :slotId AND %s
                FOR UPDATE OF s FOR SHARE OF p
                """.formatted(ELIGIBLE_SLOT, HAS_CAPACITY, VISIBLE_POPUP))
                .param("popupId", popupId)
                .param("slotId", slotId)
                .param("nowEpoch", epochSeconds(now))
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((row, index) -> new ReservationSlot(row.getBoolean("available"))).optional();
    }

    public boolean hasReservableSlot(long popupId, Instant now) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM popup_slots s
                    JOIN popups p ON p.id = s.popup_id
                    WHERE s.popup_id = :popupId AND (%s) AND %s
                )
                """.formatted(ELIGIBLE_SLOT, HAS_CAPACITY))
                .param("popupId", popupId)
                .param("nowEpoch", epochSeconds(now))
                .query(Boolean.class).single();
    }

    public void incrementBookingCount(long popupId, long slotId) {
        int updated = jdbc.sql("""
                UPDATE popup_slots SET booked_count = booked_count + 1
                WHERE popup_id = :popupId AND id = :slotId AND booked_count < capacity
                """)
                .param("popupId", popupId).param("slotId", slotId).update();
        if (updated != 1) {
            throw new IllegalStateException("The locked reservation slot could not be updated");
        }
    }

    public record ReservationSlot(boolean available) {}

    private static BigDecimal epochSeconds(Instant instant) {
        return BigDecimal.valueOf(instant.getEpochSecond()).add(BigDecimal.valueOf(instant.getNano(), 9));
    }

    public record BookableSlotRow(long slotId, Instant startsAt, Instant endsAt, int remainingCapacity) {}

    private static Instant fromEpochSeconds(BigDecimal epochSeconds) {
        return Instant.EPOCH.plus(epochSeconds.movePointRight(6).longValueExact(), ChronoUnit.MICROS);
    }

    public record DetailRow(long popupId, String name, String location, String description, LocalDate startDate,
                            Instant endsAt, Instant opensAt, int maxCompanions) {}

    public record SlotRow(long slotId, Instant startsAt, Instant endsAt, boolean available) {}

    public record PopupRow(long popupId, String name, String location, LocalDate startDate, Instant endsAt,
                           Instant opensAt, boolean hasAvailableSlot) {}

    public record OwnedPopupRow(long popupId, String name, String location, LocalDate startDate, Instant endsAt,
                                Instant opensAt, boolean hasAvailableSlot, Instant createdAt) {}

    public record OwnedDetailRow(long popupId, String name, String location, String description, LocalDate startDate,
                                 Instant endsAt, Instant opensAt, int maxCompanions, Instant createdAt) {}

    public record OwnedSlotRow(long slotId, Instant startsAt, Instant endsAt, int capacity, boolean available) {}
}
