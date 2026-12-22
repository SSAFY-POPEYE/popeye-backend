package com.popeye.backend.queue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class QueueControlRepository {
    static final int EXPIRY_BATCH_SIZE = 100;
    private static final String CLAIM_COLUMNS = """
            SELECT claim_id, generation, member_id, popup_id, ticket_id, entry_id, request_key, received_at, status
            FROM queue_reservation_claims
            """;
    @org.springframework.beans.factory.annotation.Autowired
    private io.micrometer.core.instrument.MeterRegistry meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    private final JdbcClient jdbc;
    private final Clock clock;
    private final Duration claimProcessingWindow;

    public QueueControlRepository(JdbcClient jdbc, @Qualifier("applicationClock") Clock clock,
            @Value("${popeye.queue.claim-processing-seconds:30}") long claimProcessingSeconds) {
        if (claimProcessingSeconds <= 0) throw new IllegalArgumentException("Claim processing seconds must be positive");
        this.jdbc = jdbc;
        this.clock = clock;
        this.claimProcessingWindow = Duration.ofSeconds(claimProcessingSeconds);
    }

    public record Control(String generation, boolean running) {}
    public record Popup(String popupId, Instant opensAt, Instant endsAt, boolean visible) {}
    public record Reservation(String reservationId, String ticketId) {}
    public record Context(Control control, Popup popup, Reservation reservation, long claimProcessingSeconds) {}
    public record MemberPopup(long memberId, long popupId) {}
    public record Claim(String generation, long memberId, long popupId, String ticketId, String entryId,
                        String requestKey, String claimId, Instant receivedAt) {}
    private record Attempt(Claim claim, String status) {}

    public Control control() { return control(false); }

    Control control(boolean lock) {
        return jdbc.sql("SELECT generation, running FROM queue_control WHERE id=1" + (lock ? " FOR UPDATE" : ""))
                .query((row, index) -> new Control(row.getString(1), row.getBoolean(2))).single();
    }

    public Context context(Long memberId, long popupId) {
        var queries = meters.counter("popeye.queue.context.select", "scope", memberId == null ? "public" : "member");
        queries.increment();
        var popup = jdbc.sql("""
                SELECT id, UNIX_TIMESTAMP(booking_opens_at) AS opens_epoch, operation_ends_at, visibility
                FROM popups WHERE id=:id
                """).param("id", popupId).query((row, index) -> new Popup(Long.toString(row.getLong("id")),
                        epoch(row.getBigDecimal("opens_epoch")),
                        row.getObject("operation_ends_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        "ENABLED".equals(row.getString("visibility")))).optional().orElse(null);
        queries.increment();
        var current = control();
        if (memberId != null) queries.increment();
        return new Context(current, popup, memberId == null ? null : reservation(memberId, popupId),
                claimProcessingWindow.toSeconds());
    }

    public Reservation reservation(long memberId, long popupId) {
        return jdbc.sql("SELECT id, queue_ticket_id FROM reservations WHERE user_id=:member AND popup_id=:popup")
                .param("member", memberId).param("popup", popupId)
                .query((row, index) -> new Reservation(Long.toString(row.getLong(1)), row.getString(2)))
                .optional().orElse(null);
    }

    /** Looks up many reservations with one statement. Keys without a reservation are absent. */
    Map<MemberPopup, Reservation> reservations(Collection<MemberPopup> keys) {
        var found = new HashMap<MemberPopup, Reservation>();
        if (keys.isEmpty()) return found;
        jdbc.sql("""
                SELECT popup_id, user_id, id, queue_ticket_id FROM reservations
                WHERE (popup_id, user_id) IN (:keys)
                """).param("keys", keys.stream().distinct().map(key -> new Object[]{key.popupId(), key.memberId()}).toList())
                .query(row -> {
                    found.put(new MemberPopup(row.getLong("user_id"), row.getLong("popup_id")),
                            new Reservation(Long.toString(row.getLong("id")), row.getString("queue_ticket_id")));
                });
        return found;
    }

    /** Statuses by claim ID. Claims that MySQL never recorded are absent. */
    Map<String, String> claimStatuses(List<String> claimIds) {
        var found = new HashMap<String, String>();
        if (claimIds.isEmpty()) return found;
        jdbc.sql("SELECT claim_id, status FROM queue_reservation_claims WHERE claim_id IN (:claims)")
                .param("claims", claimIds)
                .query(row -> { found.put(row.getString("claim_id"), row.getString("status")); });
        return found;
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

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String recordClaim(Claim claim) {
        requireRunningGeneration(claim.generation());
        var existing = findAttempt(claim.claimId(), "");
        if (existing.isPresent()) {
            var attempt = existing.get();
            if (!sameClaim(attempt.claim(), claim) || "FAILED".equals(attempt.status())) throw busy();
            if ("COMMITTED".equals(attempt.status())) return claim.claimId();
        }
        if (expired(claim.receivedAt())) throw busy();
        if (existing.isEmpty()) insertClaim(claim, "PENDING");
        return claim.claimId();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int expireClaims() {
        var attempts = jdbc.sql(CLAIM_COLUMNS + """
                WHERE status='PENDING' AND received_at<=:cutoff
                ORDER BY received_at, claim_id LIMIT :limit FOR UPDATE SKIP LOCKED
                """).param("cutoff", utc(clock.instant().minus(claimProcessingWindow)))
                .param("limit", EXPIRY_BATCH_SIZE).query(QueueControlRepository::attempt).list();
        for (var attempt : attempts) {
            var claim = attempt.claim();
            // The reservation writer holds this same claim row lock through its commit.
            var saved = reservation(claim.memberId(), claim.popupId());
            if (saved != null && saved.ticketId().equals(claim.ticketId())) {
                commitClaim(UUID.fromString(claim.claimId()));
            } else {
                failClaim(UUID.fromString(claim.claimId()));
            }
        }
        return attempts.size();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean retireUnregisteredClaim(Claim claim) {
        if (!expired(claim.receivedAt())) return false;
        // A writer can hold a shared generation lock and an exclusive claim lock until commit.
        // Never queue for an exclusive generation lock when the attempt already exists.
        var registered = findAttempt(claim.claimId(), "");
        if (registered.isPresent()) {
            return sameClaim(registered.get().claim(), claim) && "FAILED".equals(registered.get().status());
        }
        // Serialize a missing row with recordClaim, then recheck after acquiring the lock.
        var control = control(true);
        if (!control.running() || !control.generation().equals(claim.generation())) return false;
        var existing = findAttempt(claim.claimId(), "");
        if (existing.isPresent()) {
            var attempt = existing.get();
            return sameClaim(attempt.claim(), claim) && "FAILED".equals(attempt.status());
        }
        var saved = reservation(claim.memberId(), claim.popupId());
        if (saved != null && saved.ticketId().equals(claim.ticketId())) return false;
        insertClaim(claim, "FAILED");
        return true;
    }

    public boolean lockPendingClaim(UUID claimId, long memberId, long popupId, UUID requestKey, UUID ticketId, UUID entryId) {
        var generation = jdbc.sql("SELECT generation FROM queue_control WHERE id=1 AND running=TRUE FOR SHARE")
                .query(String.class).optional();
        return findAttempt(claimId.toString(), " FOR UPDATE")
                .filter(attempt -> "PENDING".equals(attempt.status()))
                .map(Attempt::claim)
                .filter(claim -> generation.filter(claim.generation()::equals).isPresent())
                .filter(claim -> claim.memberId() == memberId && claim.popupId() == popupId
                        && claim.requestKey().equals(requestKey.toString()) && claim.ticketId().equals(ticketId.toString())
                        && claim.entryId().equals(entryId.toString()) && !expired(claim.receivedAt()))
                .isPresent();
    }

    private void requireRunningGeneration(String generation) {
        var control = control(true);
        if (!control.running() || !control.generation().equals(generation)) throw busy();
    }

    private Optional<Attempt> findAttempt(String claimId, String lock) {
        return jdbc.sql(CLAIM_COLUMNS + "WHERE claim_id=:claim" + lock).param("claim", claimId)
                .query(QueueControlRepository::attempt).optional();
    }

    private static Attempt attempt(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        var claim = new Claim(row.getString("generation"), row.getLong("member_id"), row.getLong("popup_id"),
                row.getString("ticket_id"), row.getString("entry_id"), row.getString("request_key"),
                row.getString("claim_id"), row.getObject("received_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
        return new Attempt(claim, row.getString("status"));
    }

    private static boolean sameClaim(Claim saved, Claim incoming) {
        return saved.equals(new Claim(incoming.generation(), incoming.memberId(), incoming.popupId(),
                incoming.ticketId(), incoming.entryId(), incoming.requestKey(), incoming.claimId(),
                incoming.receivedAt().truncatedTo(ChronoUnit.MICROS)));
    }

    boolean expired(Instant receivedAt) {
        return !clock.instant().isBefore(receivedAt.truncatedTo(ChronoUnit.MICROS).plus(claimProcessingWindow));
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private void insertClaim(Claim claim, String status) {
        jdbc.sql("""
                INSERT INTO queue_reservation_claims
                    (claim_id,generation,member_id,popup_id,ticket_id,entry_id,request_key,received_at,status)
                VALUES (:claim,:generation,:member,:popup,:ticket,:entry,:key,:received,:status)
                """).param("claim", claim.claimId()).param("generation", claim.generation())
                .param("member", claim.memberId()).param("popup", claim.popupId()).param("ticket", claim.ticketId())
                .param("entry", claim.entryId()).param("key", claim.requestKey()).param("received", utc(claim.receivedAt()))
                .param("status", status).update();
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
        // A locking scan of the expiry index can deadlock with another writer holding its claim by PK.
        // Read candidates without locks, then use the writer's conditional primary-key update.
        var pending = jdbc.sql("""
                SELECT claim_id FROM queue_reservation_claims
                WHERE member_id=:member AND popup_id=:popup AND ticket_id=:ticket AND entry_id=:entry AND status='PENDING'
                ORDER BY claim_id
                """).param("member", memberId).param("popup", popupId).param("ticket", ticketId)
                .param("entry", entryId).query(String.class).list();
        for (String claimId : pending) commitClaim(UUID.fromString(claimId));
        return true;
    }

    private static Instant epoch(java.math.BigDecimal value) {
        return Instant.EPOCH.plus(value.movePointRight(6).longValueExact(), java.time.temporal.ChronoUnit.MICROS);
    }

    private static ResponseStatusException busy() { return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE); }
}
