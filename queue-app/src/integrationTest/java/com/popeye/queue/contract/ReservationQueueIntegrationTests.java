package com.popeye.queue.contract;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = QueueApplication.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {"spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
                "management.health.redis.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class ReservationQueueIntegrationTests extends QueueWorkflowSupport {

    @DynamicPropertySource
    static void queueHttpPort(DynamicPropertyRegistry properties) {
        properties.add("server.port", () -> servers().queuePort);
    }

    @Test
    void listsSlotsBeforeStartingTheTimerAndRejectsAnotherMembersToken() throws Exception {
        var entry = ready(member);
        String token = entry.path("entryToken").asString();

        expect(timeSlots(member, token), 200, "TIME_SLOT_LIST");
        expect(timeSlots(other, token), 403, "NOT_ENTERED");
        assertTrue(state(member, popup, "ENTRY_GRANTED").path("entry").path("startedAt").isNull());

        CLOCK.set(NOW.plusSeconds(360));
        expect(timeSlots(member, token), 403, "ENTRY_EXPIRED");
    }

    @Test
    void commitsOnceAndReplaysAfterTheQueueBecomesUnavailable() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        ready(other);
        long waiting = user();
        ticket(waiting);
        tick();
        state(waiting, popup, "QUEUE_WAITING");

        var first = expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(first.path("data").path("reservationId"),
                state(member, popup, "RESERVATION_CONFIRMED").path("reservationId"));
        tick();
        state(waiting, popup, "QUEUE_READY");

        CLOCK.set(NOW.plusSeconds(300));
        servers().redis("FLUSHDB");
        var replay = expect(book(member, token, key, slot), 200, "RESERVATION_CONFIRMED");
        assertEquals(first, replay);
        expect(book(member, token, key, slot + 1), 409, "IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void rejectsNewBookingsBeforeStartAndAtTheExactDeadline() throws Exception {
        String token = ready(member).path("entryToken").asString();
        String key = UUID.randomUUID().toString();
        expect(book(member, token, key, slot), 409, "ENTRY_NOT_STARTED");

        success(start(member, popup, token), 200, "ENTRY_STARTED");
        CLOCK.set(NOW.plusSeconds(300));
        expect(book(member, token, key, slot), 403, "ENTRY_EXPIRED");
        assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(0, claims(member, "PENDING"));
    }

    @Test
    void aClaimAcceptedBeforeExpiryCanFinishAfterExpiryWithTheSameKey() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        CLOCK.set(NOW.plusSeconds(300).minusNanos(1));
        invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant());

        CLOCK.set(NOW.plusSeconds(300));
        tick();
        expect(timeSlots(member, token), 403, "ENTRY_EXPIRED");
        expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "COMMITTED"));
    }

    @Test
    void lastSeatGoesToOneMemberAndFailedClaimsAllowASecondAttempt() throws Exception {
        var firstToken = ready(member).path("entryToken").asString();
        var secondToken = ready(other).path("entryToken").asString();
        success(start(member, popup, firstToken), 200, "ENTRY_STARTED");
        success(start(other, popup, secondToken), 200, "ENTRY_STARTED");
        insert("INSERT INTO popup_slots(popup_id,starts_at,ends_at,capacity,booked_count) "
                + "SELECT popup_id,DATE_ADD(starts_at, INTERVAL 1 HOUR),DATE_ADD(ends_at, INTERVAL 1 HOUR),2,1 "
                + "FROM popup_slots WHERE id=?", slot);
        try (var connection = servers().connection(); var update = connection.prepareStatement(
                "UPDATE popup_slots SET capacity=1 WHERE id=?")) {
            update.setLong(1, slot);
            update.executeUpdate();
        }

        var arrivals = new AtomicInteger();
        var results = concurrently(2, () -> {
            boolean first = arrivals.getAndIncrement() == 0;
            long user = first ? member : other;
            String token = first ? firstToken : secondToken;
            return new Attempt(user, token, book(user, token, UUID.randomUUID().toString(), slot));
        });
        assertEquals(List.of(201, 409), results.stream().map(result -> result.response().statusCode()).sorted().toList());
        var denied = results.stream().filter(result -> result.response().statusCode() == 409).findFirst().orElseThrow();
        expect(denied.response(), 409, "SLOT_SOLD_OUT");
        assertEquals(1, claims(denied.member(), "FAILED"));
        assertEquals(0, claims(denied.member(), "PENDING"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));

        long otherSlot = scalar("SELECT id FROM popup_slots WHERE popup_id=? AND id<>?", popup, slot);
        expect(book(denied.member(), denied.token(), UUID.randomUUID().toString(), otherSlot), 201, "RESERVATION_CONFIRMED");
    }

    @Test
    void databaseRollbackClearsTheClaimAndAllowsTheSameKeyToRetry() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();

        try (var connection = servers().connection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER reject_reservation_test BEFORE INSERT ON reservations FOR EACH ROW "
                    + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'test rollback'");
            try {
                expect(book(member, token, key, slot), 500, "INTERNAL_ERROR");
            } finally {
                statement.execute("DROP TRIGGER reject_reservation_test");
            }
        }
        assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, claims(member, "FAILED"));

        expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
    }

    @Test
    void concurrentRequestsWithTheSameKeyShareOneCommittedReservation() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();

        var results = concurrently(2, () -> book(member, token, key, slot));
        assertEquals(List.of(200, 201), results.stream().map(HttpResponse::statusCode).sorted().toList());
        var first = JSON.readTree(results.getFirst().body()).path("data").path("reservationId");
        assertEquals(first, JSON.readTree(results.getLast().body()).path("data").path("reservationId"));
        assertEquals(1, claims(member, "COMMITTED"));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
    }

    @Test
    void admissionWorkerReconcilesADurableFailureWhenNotificationWasMissed() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        String claim = (String) invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant());
        assertTrue(core.getBean(com.popeye.backend.queue.QueueControlRepository.class).failClaim(UUID.fromString(claim)));

        tick();
        expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "FAILED"));
        assertEquals(1, claims(member, "COMMITTED"));
    }

    @Test
    void queueOutageFailsClosedBeforeTouchingInventory() throws Exception {
        String token = ready(member).path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        servers().redis("FLUSHDB");

        expect(timeSlots(member, token), 503, "SERVICE_BUSY");
        expect(book(member, token, UUID.randomUUID().toString(), slot), 503, "SERVICE_BUSY");
        assertEquals(0, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(0, claims(member, "PENDING"));
    }

    private record Attempt(long member, String token, HttpResponse<String> response) {}

    @Test
    void completedTicketBeginReplaysOriginalClaimAndBookingNeverDuplicates() throws Exception {
        // Given: a real booking has committed and its queue completion notification has been delivered.
        var entry = ready(member);
        String token = entry.path("entryToken").asString();
        success(start(member, popup, token), 200, "ENTRY_STARTED");
        String key = UUID.randomUUID().toString();
        var first = expect(book(member, token, key, slot), 201, "RESERVATION_CONFIRMED");
        assertEquals(1, claims(member, "COMMITTED"));
        String originalClaim;
        try (var connection = servers().connection(); var query = connection.prepareStatement(
                "SELECT claim_id FROM queue_reservation_claims WHERE member_id=? AND request_key=? AND status='COMMITTED'")) {
            query.setLong(1, member); query.setString(2, key);
            try (var rows = query.executeQuery()) { assertTrue(rows.next()); originalClaim = rows.getString(1); }
        }
        // When: begin must replay its original claim even though the ticket is now COMPLETED.
        CLOCK.set(NOW.plusSeconds(301));
        assertEquals(originalClaim, invoke("queueReservationLifecycle", "beginReservation", member, popup, token, key, CLOCK.instant()));
        var replay = expect(book(member, token, key, slot), 200, "RESERVATION_CONFIRMED");
        var anotherKey = expect(book(member, token, UUID.randomUUID().toString(), slot), 200, "RESERVATION_CONFIRMED");
        // Then: replay and a new request for an already reserved popup keep the original reservation and inventory.
        assertEquals(first, replay); assertEquals(first, anotherKey);
        assertEquals(1, scalar("SELECT COUNT(*) FROM reservations WHERE user_id=? AND popup_id=?", member, popup));
        assertEquals(1, scalar("SELECT booked_count FROM popup_slots WHERE id=?", slot));
        assertEquals(1, claims(member, "COMMITTED")); assertEquals(0, claims(member, "PENDING"));
    }

    private long claims(long user, String status) throws Exception {
        return scalar("SELECT COUNT(*) FROM queue_reservation_claims WHERE member_id=? AND status=?", user, status);
    }

    private HttpResponse<String> timeSlots(long user, String token) throws Exception {
        return core("GET", "/api/popups/" + popup + "/time-slots", user, Map.of("X-Entry-Token", token), null);
    }

    private HttpResponse<String> book(long user, String token, String key, long requestedSlot) throws Exception {
        return core("POST", "/api/popups/" + popup + "/reservations", user,
                Map.of("Content-Type", "application/json", "X-Entry-Token", token, "Idempotency-Key", key),
                JSON.writeValueAsString(Map.of("slotId", Long.toString(requestedSlot))));
    }

    private static JsonNode expect(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals(code, body.path("code").asString(), response.body());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        return body;
    }
}
