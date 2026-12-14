package com.popeye.backend.reservation.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ReservationRepository {

    // TIMESTAMP columns are read as epoch seconds so the JDBC session time zone cannot shift them.
    private static final String RESERVATION_COLUMNS = """
            SELECT r.id, r.reservation_number, UNIX_TIMESTAMP(r.created_at) AS created_at_epoch,
                   p.id AS popup_id, p.name, p.location, p.max_companions,
                   s.id AS slot_id, UNIX_TIMESTAMP(s.starts_at) AS starts_at_epoch,
                   UNIX_TIMESTAMP(s.ends_at) AS ends_at_epoch
            FROM reservations r
            JOIN popups p ON p.id = r.popup_id
            JOIN popup_slots s ON s.popup_id = r.popup_id AND s.id = r.slot_id
            """;

    private final JdbcClient jdbc;

    public ReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the reservation only when it belongs to the member, so other members' IDs look missing. */
    public Optional<ReservationRow> findOwned(long reservationId, long memberId) {
        return jdbc.sql(RESERVATION_COLUMNS + "WHERE r.id = :reservationId AND r.user_id = :memberId")
                .param("reservationId", reservationId)
                .param("memberId", memberId)
                .query((row, rowNumber) -> toRow(row))
                .optional();
    }

    public long countOwned(long memberId) {
        return jdbc.sql("SELECT COUNT(*) FROM reservations r WHERE r.user_id = :memberId")
                .param("memberId", memberId)
                .query(Long.class)
                .single();
    }

    /** Newest first; equal creation times fall back to the higher reservation ID. */
    public List<ReservationRow> findOwnedPage(long memberId, int size, long offset) {
        return jdbc.sql(RESERVATION_COLUMNS + """
                WHERE r.user_id = :memberId
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT :size OFFSET :offset
                """)
                .param("memberId", memberId)
                .param("size", size)
                .param("offset", offset)
                .query((row, rowNumber) -> toRow(row))
                .list();
    }

    private static ReservationRow toRow(ResultSet row) throws SQLException {
        return new ReservationRow(row.getLong("id"), row.getString("reservation_number"),
                row.getLong("popup_id"), row.getString("name"), row.getString("location"),
                row.getInt("max_companions"), row.getLong("slot_id"),
                fromEpochSeconds(row.getBigDecimal("starts_at_epoch")),
                fromEpochSeconds(row.getBigDecimal("ends_at_epoch")),
                fromEpochSeconds(row.getBigDecimal("created_at_epoch")));
    }

    private static Instant fromEpochSeconds(BigDecimal epochSeconds) {
        return Instant.EPOCH.plus(epochSeconds.movePointRight(6).longValueExact(), ChronoUnit.MICROS);
    }

    public record ReservationRow(long reservationId, String reservationNumber, long popupId, String popupName,
                                 String location, int maxCompanions, long slotId, Instant startsAt,
                                 Instant endsAt, Instant createdAt) {}
}
