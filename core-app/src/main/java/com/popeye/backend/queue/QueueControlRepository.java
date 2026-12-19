package com.popeye.backend.queue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class QueueControlRepository {
    private final JdbcClient jdbc;

    public QueueControlRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public record Control(String generation, boolean running) {}
    public record Popup(String popupId, Instant opensAt, Instant endsAt, boolean visible) {}
    public record Reservation(String reservationId, String ticketId) {}
    public record Context(Control control, Popup popup, Reservation reservation) {}
    public record Claim(String generation, long memberId, long popupId, String ticketId, String entryId,
                        String requestKey, String claimId, Instant receivedAt) {}

    public Control control() { return control(false); }

    private Control control(boolean lock) {
        return jdbc.sql("SELECT generation, running FROM queue_control WHERE id=1" + (lock ? " FOR UPDATE" : ""))
                .query((row, index) -> new Control(row.getString(1), row.getBoolean(2))).single();
    }

    @Transactional(readOnly = true)
    public Context context(Long memberId, long popupId) {
        var popup = jdbc.sql("""
                SELECT id, UNIX_TIMESTAMP(booking_opens_at) AS opens_epoch, operation_ends_at, visibility
                FROM popups WHERE id=:id
                """).param("id", popupId).query((row, index) -> new Popup(Long.toString(row.getLong("id")),
                        epoch(row.getBigDecimal("opens_epoch")),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        "ENABLED".equals(row.getString("visibility")))).optional().orElse(null);
        return new Context(control(), popup, memberId == null ? null : reservation(memberId, popupId));
    }

    public Reservation reservation(long memberId, long popupId) {
        return jdbc.sql("SELECT id, queue_ticket_id FROM reservations WHERE user_id=:member AND popup_id=:popup")
                .param("member", memberId).param("popup", popupId)
                .query((row, index) -> new Reservation(Long.toString(row.getLong(1)), row.getString(2)))
                .optional().orElse(null);
    }

    public void pause(String generation) {
        jdbc.sql("UPDATE queue_control SET running=FALSE WHERE id=1 AND generation=:generation")
                .param("generation", generation).update();
    }

    @Transactional
    public Control prepareRecovery() {
        control(true);
        jdbc.sql("""
                UPDATE queue_reservation_claims c JOIN reservations r
                    ON r.user_id=c.member_id AND r.popup_id=c.popup_id AND r.queue_ticket_id=c.ticket_id
                SET c.status='COMMITTED' WHERE c.status='PENDING'
                """).update();
        long unresolved = jdbc.sql("SELECT COUNT(*) FROM queue_reservation_claims WHERE status='PENDING'")
                .query(Long.class).single();
        if (unresolved != 0) throw busy();
        String generation = UUID.randomUUID().toString();
        jdbc.sql("UPDATE queue_control SET generation=:generation, running=FALSE WHERE id=1")
                .param("generation", generation).update();
        return new Control(generation, false);
    }

    public void activate(String generation) {
        if (jdbc.sql("UPDATE queue_control SET running=TRUE WHERE id=1 AND generation=:generation")
                .param("generation", generation).update() != 1) throw busy();
    }

    @Transactional
    public String recordClaim(Claim claim) {
        var control = control(true);
        if (!control.running() || !control.generation().equals(claim.generation())) throw busy();
        var existing = jdbc.sql("""
                SELECT generation, member_id, popup_id, ticket_id, entry_id, request_key, received_at
                FROM queue_reservation_claims WHERE claim_id=:claim
                """).param("claim", claim.claimId())
                .query((row, index) -> new Claim(row.getString("generation"), row.getLong("member_id"), row.getLong("popup_id"),
                        row.getString("ticket_id"), row.getString("entry_id"), row.getString("request_key"), claim.claimId(),
                        row.getObject("received_at", LocalDateTime.class).toInstant(ZoneOffset.UTC))).optional();
        if (existing.isPresent()) {
            var saved = existing.get();
            if (saved.memberId() != claim.memberId() || saved.popupId() != claim.popupId()
                    || !saved.ticketId().equals(claim.ticketId()) || !saved.entryId().equals(claim.entryId())
                    || !saved.requestKey().equals(claim.requestKey()) || !saved.generation().equals(claim.generation())) throw busy();
            return saved.claimId();
        }
        jdbc.sql("""
                INSERT INTO queue_reservation_claims
                    (claim_id,generation,member_id,popup_id,ticket_id,entry_id,request_key,received_at)
                VALUES (:claim,:generation,:member,:popup,:ticket,:entry,:key,:received)
                """).param("claim", claim.claimId()).param("generation", claim.generation())
                .param("member", claim.memberId()).param("popup", claim.popupId()).param("ticket", claim.ticketId())
                .param("entry", claim.entryId()).param("key", claim.requestKey())
                .param("received", LocalDateTime.ofInstant(claim.receivedAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC)).update();
        return claim.claimId();
    }

    public boolean lockPendingClaim(UUID claimId, long memberId, long popupId, UUID requestKey, UUID ticketId, UUID entryId) {
        return jdbc.sql("""
                SELECT status FROM queue_reservation_claims
                WHERE claim_id=:claim AND member_id=:member AND popup_id=:popup AND request_key=:key
                    AND ticket_id=:ticket AND entry_id=:entry
                FOR UPDATE
                """).param("claim", claimId.toString()).param("member", memberId).param("popup", popupId)
                .param("key", requestKey.toString()).param("ticket", ticketId.toString()).param("entry", entryId.toString())
                .query(String.class).optional().filter("PENDING"::equals).isPresent();
    }

    public void commitClaim(UUID claimId) {
        jdbc.sql("UPDATE queue_reservation_claims SET status='COMMITTED' WHERE claim_id=:claim AND status='PENDING'")
                .param("claim", claimId.toString()).update();
    }

    public boolean failClaim(UUID claimId) {
        return jdbc.sql("UPDATE queue_reservation_claims SET status='FAILED' WHERE claim_id=:claim AND status='PENDING'")
                .param("claim", claimId.toString()).update() == 1;
    }

    public boolean failedClaim(String claimId, long memberId, long popupId, String ticketId, String entryId) {
        return jdbc.sql("""
                SELECT status FROM queue_reservation_claims
                WHERE claim_id=:claim AND member_id=:member AND popup_id=:popup AND ticket_id=:ticket AND entry_id=:entry
                """).param("claim", claimId).param("member", memberId).param("popup", popupId)
                .param("ticket", ticketId).param("entry", entryId)
                .query(String.class).optional().filter("FAILED"::equals).isPresent();
    }

    public boolean committed(long memberId, long popupId, String ticketId, String entryId, String reservationId) {
        var saved = reservation(memberId, popupId);
        if (saved == null || !saved.reservationId().equals(reservationId) || !saved.ticketId().equals(ticketId)) return false;
        jdbc.sql("""
                UPDATE queue_reservation_claims SET status='COMMITTED'
                WHERE member_id=:member AND popup_id=:popup AND ticket_id=:ticket AND entry_id=:entry AND status='PENDING'
                """).param("member", memberId).param("popup", popupId).param("ticket", ticketId)
                .param("entry", entryId).update();
        return true;
    }

    private static Instant epoch(java.math.BigDecimal value) {
        return Instant.EPOCH.plus(value.movePointRight(6).longValueExact(), java.time.temporal.ChronoUnit.MICROS);
    }

    private static ResponseStatusException busy() { return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE); }
}
