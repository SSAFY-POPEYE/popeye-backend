package com.popeye.backend.reservation;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
class ReservationRepository {

    private static final String COLUMNS = """
            r.id, r.reservation_number, r.popup_id, r.slot_id,
            UNIX_TIMESTAMP(r.created_at) AS created_at_epoch
            """;

    private static final String DETAILS = """
            SELECT %s, p.name, p.location, p.max_companions,
                   UNIX_TIMESTAMP(s.starts_at) AS starts_at_epoch,
                   UNIX_TIMESTAMP(s.ends_at) AS ends_at_epoch
            FROM reservations r
            JOIN popups p ON p.id = r.popup_id
            JOIN popup_slots s ON s.popup_id = r.popup_id AND s.id = r.slot_id
            """.formatted(COLUMNS);

    private final JdbcClient jdbc;

    ReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<ReservationRow> findOwned(long reservationId, long memberId) {
        return jdbc.sql(DETAILS + "WHERE r.id = :reservationId AND r.user_id = :memberId")
                .param("reservationId", reservationId).param("memberId", memberId)
                .query(ReservationRepository::mapDetails).optional();
    }

    long countOwned(long memberId) {
        return jdbc.sql("SELECT COUNT(*) FROM reservations WHERE user_id = :memberId")
                .param("memberId", memberId).query(Long.class).single();
    }

    List<ReservationRow> findOwnedPage(long memberId, int size, long offset) {
        return jdbc.sql(DETAILS + """
                WHERE r.user_id = :memberId
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT :size OFFSET :offset
                """)
                .param("memberId", memberId).param("size", size).param("offset", offset)
                .query(ReservationRepository::mapDetails).list();
    }

    boolean lockMember(long memberId) {
        return jdbc.sql("SELECT id FROM users WHERE id = :memberId FOR UPDATE")
                .param("memberId", memberId).query(Long.class).optional().isPresent();
    }

    Optional<Replay> findByKey(long memberId, UUID key) {
        return jdbc.sql("""
                SELECT %s, r.slot_id AS requested_slot_id
                FROM reservations r
                WHERE r.user_id = :memberId AND r.idempotency_key = :key
                UNION ALL
                SELECT %s, a.requested_slot_id
                FROM reservation_request_aliases a
                JOIN reservations r ON r.id = a.reservation_id AND r.user_id = a.user_id
                WHERE a.user_id = :memberId AND a.idempotency_key = :key
                """.formatted(COLUMNS, COLUMNS))
                .param("memberId", memberId).param("key", key.toString())
                .query((row, index) -> new Replay(map(row, index), row.getLong("requested_slot_id")))
                .optional();
    }

    Optional<Booking> findByPopup(long memberId, long popupId) {
        return jdbc.sql("""
                SELECT %s
                FROM reservations r
                WHERE r.popup_id = :popupId AND r.user_id = :memberId
                """.formatted(COLUMNS))
                .param("memberId", memberId).param("popupId", popupId).query(ReservationRepository::map).optional();
    }

    void recordAlias(long memberId, UUID key, long reservationId, long requestedSlotId) {
        jdbc.sql("""
                INSERT INTO reservation_request_aliases (user_id, idempotency_key, reservation_id, requested_slot_id)
                VALUES (:memberId, :key, :reservationId, :requestedSlotId)
                """)
                .param("memberId", memberId).param("key", key.toString()).param("reservationId", reservationId)
                .param("requestedSlotId", requestedSlotId).update();
    }

    boolean ticketUsed(UUID ticketId) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM reservations WHERE queue_ticket_id = :ticketId)")
                .param("ticketId", ticketId.toString()).query(Boolean.class).single();
    }

    Booking insert(ReservationService.Command command, UUID ticketId, String number, Instant createdAt) {
        var keyHolder = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO reservations (reservation_number, popup_id, slot_id, user_id, queue_ticket_id,
                                          idempotency_key, created_at)
                VALUES (:number, :popupId, :slotId, :memberId, :ticketId, :key, FROM_UNIXTIME(:createdAtEpoch))
                """)
                .param("number", number).param("popupId", command.popupId()).param("slotId", command.slotId())
                .param("memberId", command.memberId()).param("ticketId", ticketId.toString())
                .param("key", command.key().toString())
                .param("createdAtEpoch", BigDecimal.valueOf(createdAt.getEpochSecond())
                        .add(BigDecimal.valueOf(createdAt.getNano(), 9)))
                .update(keyHolder, "id");
        jdbc.sql("INSERT INTO queue_outbox(popup_id, member_id) VALUES (?, ?)")
                .param(command.popupId()).param(command.memberId()).update();
        return new Booking(keyHolder.getKey().longValue(), number, command.popupId(), command.slotId(), createdAt);
    }

    private static ReservationRow mapDetails(ResultSet row, int index) throws SQLException {
        return new ReservationRow(map(row, index), row.getString("name"), row.getString("location"),
                row.getInt("max_companions"), fromEpochSeconds(row.getBigDecimal("starts_at_epoch")),
                fromEpochSeconds(row.getBigDecimal("ends_at_epoch")));
    }

    private static Booking map(ResultSet row, int index) throws SQLException {
        Instant createdAt = fromEpochSeconds(row.getBigDecimal("created_at_epoch"));
        return new Booking(row.getLong("id"), row.getString("reservation_number"), row.getLong("popup_id"),
                row.getLong("slot_id"), createdAt);
    }

    private static Instant fromEpochSeconds(BigDecimal seconds) {
        return Instant.EPOCH.plus(seconds.movePointRight(6).longValueExact(), ChronoUnit.MICROS);
    }

    record ReservationRow(Booking booking, String popupName, String location, int maxCompanions,
                          Instant startsAt, Instant endsAt) {}

    record Booking(long id, String number, long popupId, long slotId, Instant createdAt) {}

    record Replay(Booking booking, long requestedSlotId) {}
}
