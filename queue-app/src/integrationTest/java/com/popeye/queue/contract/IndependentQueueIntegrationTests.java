package com.popeye.queue.contract;

import java.util.Map;
import java.util.UUID;

import com.popeye.auth.InternalServiceSecurity;
import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.global-capacity=2",
        "popeye.queue.independent=true"})
@AutoConfigureMockMvc
class IndependentQueueIntegrationTests extends QueueWorkflowSupport {
    private static final String PREFIX = "{popeye-queue}:";
    @Override boolean independent() { return true; }

    private String operator(String action, String generation) throws Exception {
        var response = core("POST", "/internal/queue/" + action, 0,
                Map.of(InternalServiceSecurity.HEADER, "queue-contract-test-only", "Content-Type", "application/json"),
                JSON.writeValueAsString(Map.of("generation", generation)));
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private String prepare() throws Exception {
        return JSON.readTree(operator("recover", "")).path("generation").asString();
    }

    @Test void stagesEmptyIndexThenCatchesUpBeforeExplicitActivation() throws Exception {
        String generation = prepare();
        String index = PREFIX + generation + ":reserved:" + popup;
        assertEquals(generation, servers().redis("HGET", index, "_ready"));
        assertNull(servers().redis("GET", PREFIX + "generation"));
        long reservation = reserve(member, popup, UUID.randomUUID().toString());
        operator("activate", generation);
        assertEquals(Long.toString(reservation), servers().redis("HGET", index, Long.toString(member)));
        assertEquals(generation, servers().redis("GET", PREFIX + "generation"));
        operator("pause", generation);
        assertNull(servers().redis("GET", PREFIX + "generation"));
    }

    private String activate() throws Exception {
        String generation = prepare();
        operator("activate", generation);
        return generation;
    }

    @org.springframework.test.annotation.DirtiesContext
    @Test void issueWithoutCoreAndFenceLostIndexOrLease() throws Exception {
        reserve(other, popup, UUID.randomUUID().toString());
        long future = popup(NOW.plusSeconds(1), NOW.plusSeconds(9), "ENABLED", 0);
        long hidden = popup(NOW, NOW.plusSeconds(9), "DISABLED", 0);
        String root = PREFIX + activate() + ":";
        stopCore();
        var ids = concurrently(8, () -> {
            var result = issue(member, popup).andReturn().getResponse();
            assertTrue(java.util.Set.of(200, 201).contains(result.getStatus()));
            return JSON.readTree(result.getContentAsString()).at("/data/ticket/ticketId").asString();
        });
        assertEquals(1, new java.util.HashSet<>(ids).size());
        assertEquals(1L, servers().redis("HLEN", root + "tickets:" + popup));
        error(issue(other, popup), 409, "ALREADY_RESERVED");
        error(issue(member, future), 403, "QUEUE_NOT_OPEN");
        error(issue(member, hidden), 404, "POPUP_NOT_FOUND");
        servers().redis("DEL", root + "reserved:" + popup);
        error(issue(member, popup), 503, "SERVICE_BUSY");
        servers().redis("DEL", root + "lease");
        error(issue(member, future), 503, "SERVICE_BUSY");
    }

    @org.springframework.test.annotation.DirtiesContext
    @Test void pollingAndEntryRespectDeadlinesAndReservationWithoutCore() throws Exception {
        long confirmed = reserve(other, popup, UUID.randomUUID().toString());
        String generation = activate();
        String id = ticket(member);
        tick();
        stopCore();
        assertEquals(1, success(snapshot(popup), 200, "QUEUE_STATUS").path("currentEntryNumber").asInt());
        assertEquals(Long.toString(confirmed), state(other, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        assertEquals(Long.toString(confirmed), success(enter(other, popup, id), 200, "RESERVATION_CONFIRMED").path("reservationId").asString());
        CLOCK.set(NOW.plusSeconds(2));
        String token = granted(member, popup, id).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        CLOCK.set(NOW.plusSeconds(302));
        error(start(member, popup, token), 403, "ENTRY_EXPIRED");
        var next = success(issue(member, popup, JSON.writeValueAsString(Map.of("requeueFromTicketId", id))),
                201, "QUEUE_WAITING");
        assertEquals(2, next.path("ticket").path("number").asInt());
        servers().redis("HDEL", PREFIX + generation + ":meta:" + popup, "ready");
        error(snapshot(popup), 503, "SERVICE_BUSY");
    }

    private java.net.http.HttpResponse<String> book(long user, String token, String key) throws Exception {
        return core("POST", "/api/popups/" + popup + "/reservations", user,
                Map.of("Content-Type", "application/json", "X-Entry-Token", token, "Idempotency-Key", key),
                JSON.writeValueAsString(Map.of("slotId", Long.toString(slot))));
    }

    @Test void verifyAndClaimWithoutQueueHttpAndReplayAfterRedisLoss() throws Exception {
        activate();
        String token = ready(member).path("entryToken").asString();
        var headers = Map.of("X-Entry-Token", token);
        String path = "/api/popups/" + popup + "/time-slots";
        assertEquals(200, core("GET", path, member, headers, null).statusCode());
        assertEquals(403, core("GET", path, other, headers, null).statusCode());
        String key = UUID.randomUUID().toString();
        assertEquals(409, book(member, token, key).statusCode());
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        var response = book(member, token, key);
        assertEquals(201, response.statusCode(), response.body());
        String id = JSON.readTree(response.body()).at("/data/reservationId").asString();
        assertEquals(id, state(member, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        error(issue(member, popup), 409, "ALREADY_RESERVED");
        servers().redis("FLUSHDB");
        assertEquals(200, book(member, token, key).statusCode());
    }

    @Test void concurrentClaimsNeverOversellTheLastSeat() throws Exception {
        activate();
        String one = ready(member).path("entryToken").asString();
        String two = ready(other).path("entryToken").asString();
        success(start(member, popup, one), 200, "ENTRY_STARTED");
        success(start(other, popup, two), 200, "ENTRY_STARTED");
        try (var db = servers().connection(); var update = db.prepareStatement("UPDATE popup_slots SET capacity=1 WHERE id=?")) {
            update.setLong(1, slot);
            update.executeUpdate();
        }
        var index = new java.util.concurrent.atomic.AtomicInteger();
        var statuses = concurrently(6, () -> {
            boolean first = index.getAndIncrement() % 2 == 0;
            return book(first ? member : other, first ? one : two, UUID.randomUUID().toString()).statusCode();
        });
        assertEquals(1, statuses.stream().filter(status -> status == 201).count(), statuses.toString());
        assertTrue(statuses.stream().allMatch(status -> java.util.Set.of(200, 201, 409).contains(status)), statuses.toString());
        assertEquals(1, scalar("SELECT COUNT(*) FROM reservations WHERE popup_id=?", popup));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
    }

    private void synchronizeQueue() throws Exception {
        var worker = core.getBean("queueSynchronizer");
        worker.getClass().getMethod("runOnce").invoke(worker);
    }

    @Test void replaysMissingCompletionAndReconcilesDbOnlyClaims() throws Exception {
        String generation = activate();
        String root = PREFIX + generation + ":";
        var entry = ready(member);
        String id = entry.path("ticketId").asString();
        long reservation = reserve(member, popup, id);
        for (int i = 0; i < 2; i++) {
            insert("INSERT INTO queue_outbox(popup_id,member_id) VALUES (?,?)", popup, member);
        }
        synchronizeQueue();
        assertEquals(Long.toString(reservation), state(member, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        assertEquals(0L, servers().redis("SCARD", root + "active"));
        assertEquals(0, scalar("SELECT COUNT(*) FROM queue_outbox WHERE popup_id=? AND delivered_at IS NULL", popup));
        var control = core.getBean(com.popeye.backend.queue.QueueControlRepository.class);
        String claim = UUID.randomUUID().toString();
        control.recordClaim(new com.popeye.backend.queue.QueueControlRepository.Claim(generation, other, popup,
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), "db-only", claim, CLOCK.instant()));
        CLOCK.set(NOW.plusSeconds(31));
        synchronizeQueue();
        assertEquals(1, scalar("SELECT COUNT(*) FROM queue_reservation_claims WHERE claim_id=? AND status='FAILED'", claim));
    }

    /** A reservation request that reached Redis but has not been settled there. */
    private com.popeye.backend.queue.QueueControlRepository.Claim pendingClaim(String generation, long user, java.time.Instant at)
            throws Exception {
        var claim = new com.popeye.backend.queue.QueueControlRepository.Claim(generation, user, popup,
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), at);
        var ticket = new java.util.HashMap<String, Object>(Map.of("id", claim.ticketId(), "popup", Long.toString(popup),
                "member", Long.toString(user), "number", 1, "state", "ENTERED", "entryId", claim.entryId(), "pending", true,
                "claimId", claim.claimId(), "claimKey", claim.requestKey()));
        ticket.putAll(Map.of("claimSec", at.getEpochSecond(), "claimNano", at.getNano(), "startSec", at.getEpochSecond(),
                "startNano", at.getNano(), "expireSec", at.getEpochSecond() + 300));
        String root = PREFIX + generation + ":";
        servers().redis("HSET", root + "tickets:" + popup, claim.ticketId(), JSON.writeValueAsString(ticket));
        servers().redis("SADD", root + "pending", popup + "|" + claim.ticketId());
        return claim;
    }

    @org.junit.jupiter.api.AfterEach void settleClaims() throws Exception {
        // An unexpired claim would make the next scenario's recovery wait.
        try (var db = servers().connection(); var update = db.createStatement()) {
            update.executeUpdate("UPDATE queue_reservation_claims SET status='FAILED' WHERE status='PENDING'");
        }
    }

    private boolean pending(com.popeye.backend.queue.QueueControlRepository.Claim claim) throws Exception {
        return servers().redis("SISMEMBER", PREFIX + claim.generation() + ":pending", popup + "|" + claim.ticketId()).equals(1L);
    }

    private long selects() throws Exception {
        try (var db = servers().connection(); var rows = db.createStatement().executeQuery("SHOW GLOBAL STATUS LIKE 'Com_select'")) {
            assertTrue(rows.next());
            return rows.getLong(2);
        }
    }

    @Test void reconcilesManyPendingClaimsWithoutQueryingEachOne() throws Exception {
        String generation = activate();
        var control = core.getBean(com.popeye.backend.queue.QueueControlRepository.class);
        var processing = new java.util.ArrayList<com.popeye.backend.queue.QueueControlRepository.Claim>();
        for (int i = 0; i < 40; i++) {
            var claim = pendingClaim(generation, 1_000_000 + i, NOW.minusSeconds(5));
            control.recordClaim(claim);
            processing.add(claim);
        }
        var failed = pendingClaim(generation, other, NOW.minusSeconds(5));
        control.recordClaim(failed);
        assertTrue(control.failClaim(UUID.fromString(failed.claimId())));
        var saved = pendingClaim(generation, member, NOW.minusSeconds(5));
        control.recordClaim(saved);
        long reservation = reserve(member, popup, saved.ticketId());
        var unregistered = pendingClaim(generation, 2_000_000, NOW.minusSeconds(31));
        var justStarted = pendingClaim(generation, 2_000_001, NOW);
        control.recordClaim(justStarted);
        control.failClaim(UUID.fromString(justStarted.claimId()));

        long before = selects();
        synchronizeQueue();
        long used = selects() - before;

        assertTrue(used <= 20, "SELECT statements for 44 pending claims: " + used);
        for (var claim : processing) assertTrue(pending(claim));
        assertFalse(pending(failed));
        assertFalse(pending(saved));
        assertEquals(Long.toString(reservation), state(member, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        assertEquals(1, scalar("SELECT COUNT(*) FROM queue_reservation_claims WHERE claim_id=? AND status='COMMITTED'", saved.claimId()));
        assertFalse(pending(unregistered));
        assertEquals(1, scalar("SELECT COUNT(*) FROM queue_reservation_claims WHERE claim_id=? AND status='FAILED'", unregistered.claimId()));
        // Its own request normally settles it; the next runs pick it up only if that did not happen.
        assertTrue(pending(justStarted));
        CLOCK.set(NOW.plusSeconds(3));
        synchronizeQueue();
        assertFalse(pending(justStarted));
    }

    @Test void drainsBacklogLargerThanOneBatchBeforeRenewingTheLease() throws Exception {
        String generation = activate();
        String lease = PREFIX + generation + ":lease";
        reserve(member, popup, UUID.randomUUID().toString());
        for (int i = 0; i < 250; i++) insert("INSERT INTO queue_outbox(popup_id,member_id) VALUES (?,?)", popup, member);
        servers().redis("PEXPIRE", lease, "6000");
        synchronizeQueue();
        assertEquals(0, scalar("SELECT COUNT(*) FROM queue_outbox WHERE delivered_at IS NULL"));
        assertTrue((Long) servers().redis("PTTL", lease) > 6000);
    }

    @Test void undeliverableEventStillBlocksLeaseRenewal() throws Exception {
        String generation = activate();
        String lease = PREFIX + generation + ":lease";
        // No reservation row exists for this event, so delivery must fail instead of being skipped.
        long event = insert("INSERT INTO queue_outbox(popup_id,member_id) VALUES (?,?)", popup, member);
        try {
            servers().redis("PEXPIRE", lease, "6000");
            assertThrows(java.lang.reflect.InvocationTargetException.class, this::synchronizeQueue);
            assertTrue((Long) servers().redis("PTTL", lease) <= 6000);
            assertEquals(1, scalar("SELECT COUNT(*) FROM queue_outbox WHERE id=? AND delivered_at IS NULL", event));
        } finally {
            try (var db = servers().connection(); var delete = db.prepareStatement("DELETE FROM queue_outbox WHERE id=?")) {
                delete.setLong(1, event);
                delete.executeUpdate();
            }
        }
    }

    @Test void synchronizesWhileReservationsHoldEveryPooledConnection() throws Exception {
        String generation = activate();
        String lease = PREFIX + generation + ":lease";
        var control = core.getBean(com.popeye.backend.queue.QueueControlRepository.class);
        // Cover every database path of the synchronizer: expiry, reconciliation, popup and member events.
        var expired = pendingClaim(generation, 3_000_000, NOW.minusSeconds(20));
        control.recordClaim(expired);
        var unregistered = pendingClaim(generation, 3_000_001, NOW.minusSeconds(20));
        var saved = pendingClaim(generation, member, NOW);
        control.recordClaim(saved);
        reserve(member, popup, saved.ticketId());
        insert("INSERT INTO queue_outbox(popup_id) VALUES (?)", popup);
        insert("INSERT INTO queue_outbox(popup_id,member_id) VALUES (?,?)", popup, member);
        CLOCK.set(NOW.plusSeconds(11));
        servers().redis("PEXPIRE", lease, "6000");

        var pool = core.getBean(javax.sql.DataSource.class);
        var held = new java.util.ArrayList<java.sql.Connection>();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            // The default HikariCP pool size, which production also uses.
            for (int i = 0; i < 10; i++) held.add(pool.getConnection());
            executor.submit(() -> { synchronizeQueue(); return null; }).get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            for (var connection : held) connection.close();
            executor.shutdown();
            assertTrue(executor.awaitTermination(40, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertTrue((Long) servers().redis("PTTL", lease) > 6000);
        for (var claim : java.util.List.of(expired, unregistered, saved)) assertFalse(pending(claim));
        assertEquals(0, scalar("SELECT COUNT(*) FROM queue_outbox WHERE popup_id=? AND delivered_at IS NULL", popup));
    }

    @Test void workerAdmitsAndExpiresWithoutCallingCore() throws Exception {
        activate();
        String id = ticket(member);
        stopCore();
        tick();
        state(member, popup, "QUEUE_READY");
        CLOCK.set(NOW.plusSeconds(180));
        tick();
        error(enter(member, popup, id), 409, "TURN_MISSED");
    }

    @Test void persistedRedisCannotAuthorizeAfterRestartAndManualResumeFencesOldToken() throws Exception {
        String generation = activate();
        String token = ready(member).path("entryToken").asString();
        servers().redis("SAVE");
        try {
            QueueTestInfrastructure.docker("restart", servers().redis);
            servers().awaitReady();
            assertEquals(generation, servers().redis("GET", PREFIX + "generation"));
            // The socket probe uses a fresh connection. Require both actual Lettuce clients
            // to see the restored marker so a transport outage cannot satisfy the 503 checks.
            for (var application : java.util.List.of(context, core)) {
                var client = application.getBean(org.springframework.data.redis.core.StringRedisTemplate.class);
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                        .ignoreExceptionsInstanceOf(org.springframework.dao.DataAccessException.class)
                        .until(() -> generation.equals(client.opsForValue().get(PREFIX + "generation")));
            }
            error(issue(other, popup), 503, "SERVICE_BUSY");
            error(start(member, popup, token), 503, "SERVICE_BUSY");
            operator("resume", "");
            assertNotEquals(generation, servers().redis("GET", PREFIX + "generation"));
            error(start(member, popup, token), 403, "NOT_ENTERED");
            assertEquals(1, issued(member, popup).path("ticket").path("number").asInt());
        } finally {
            QueueTestInfrastructure.docker("exec", servers().redis, "rm", "-f", "/data/dump.rdb");
        }
    }

    @Test void simultaneousWorkersShareOneCallBudgetEvenAfterSlotRelease() throws Exception {
        activate();
        String first = ticket(member);
        ticket(other);
        long waiting = user();
        ticket(waiting);
        concurrently(6, () -> { tick(); return true; });
        state(waiting, popup, "QUEUE_WAITING");
        var entry = granted(member, popup, first);
        String token = entry.path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        assertEquals(201, book(member, token, UUID.randomUUID().toString()).statusCode());
        tick();
        state(waiting, popup, "QUEUE_WAITING");
        CLOCK.set(NOW.plusSeconds(1));
        tick();
        state(waiting, popup, "QUEUE_READY");
    }
}
