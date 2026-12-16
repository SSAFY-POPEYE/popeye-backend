package com.popeye.queue.contract;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class QueueAdmissionIntegrationTests extends QueueWorkflowSupport {
    @Test void calledButNotEnteredMembersOccupyTheGlobalBookingLimitAcrossPopups() throws Exception {
        // Given
        long secondPopup = popup(NOW.minusSeconds(1), NOW.plusSeconds(86400), "ENABLED", 0);
        ticket(member); ticket(other); tick();
        long waiting = user(); issued(waiting, secondPopup);
        // When
        tick(); tick();
        // Then
        state(member, popup, "QUEUE_READY"); state(other, popup, "QUEUE_READY");
        state(waiting, secondPopup, "QUEUE_WAITING");
        // Public and personal queue queries remain usable even with no available booking slot.
        success(snapshot(secondPopup), 200, "QUEUE_STATUS");
    }
    @Test void missedCallsReleaseSlotsOnlyOnceAndKeepQueueOrder() throws Exception {
        // Given
        ticket(member); ticket(other); long third = user(); long fourth = user(); long fifth = user();
        ticket(third); ticket(fourth); ticket(fifth); tick();
        CLOCK.set(NOW.plusSeconds(180));
        // When: duplicate workers contend over the same expired calls.
        concurrently(8, () -> { tick(); return true; });
        // Then
        state(member, popup, "TURN_MISSED"); state(other, popup, "TURN_MISSED");
        state(third, popup, "QUEUE_READY"); state(fourth, popup, "QUEUE_READY");
        state(fifth, popup, "QUEUE_WAITING");
        tick(); state(fifth, popup, "QUEUE_WAITING");
    }
    @Test void expiredBookingReleasesOneSlotAndDuplicateExpiryCannotOverAdmit() throws Exception {
        // Given
        var entry = ready(member); var second = ready(other);
        long third = user(); long fourth = user(); long fifth = user(); ticket(third); ticket(fourth); ticket(fifth);
        CLOCK.set(NOW.plusSeconds(360));
        // When
        concurrently(8, () -> { tick(); return true; });
        // Then
        state(member, popup, "ENTRY_EXPIRED"); state(other, popup, "ENTRY_EXPIRED");
        state(third, popup, "QUEUE_READY"); state(fourth, popup, "QUEUE_READY"); state(fifth, popup, "QUEUE_WAITING");
        error(start(member, popup, entry.path("entryToken").asString()), 403, "ENTRY_EXPIRED");
        error(start(other, popup, second.path("entryToken").asString()), 403, "ENTRY_EXPIRED");
        tick(); state(fifth, popup, "QUEUE_WAITING");
    }
    @Test void fullBookingCapacityDoesNotGatePublicDetailLoginOrExistingReservationRead() throws Exception {
        // Given
        var entry = ready(member); ready(other);
        long reservation = reserve(member, popup, entry.path("ticketId").asString());
        String email;
        try (var connection = servers().connection(); var query = connection.prepareStatement("SELECT email FROM users WHERE id=?")) {
            query.setLong(1, member); try (var result = query.executeQuery()) { assertTrue(result.next()); email = result.getString(1); }
        }
        // When / Then: core HTTP is real, with no X-Entry-Token and no bypass controller.
        assertEquals(200, core("GET", "/api/popups", 0, Map.of(), null).statusCode());
        assertEquals(200, core("GET", "/api/popups/" + popup, 0, Map.of(), null).statusCode());
        var login = core("POST", "/api/auth/login", 0, Map.of("Content-Type", "application/json"),
                JSON.writeValueAsString(Map.of("email", email, "password", "QueuePass123!")));
        assertEquals(200, login.statusCode()); assertEquals("LOGIN_COMPLETED", JSON.readTree(login.body()).path("code").asString());
        assertEquals(200, core("GET", "/api/reservations/" + reservation, member, Map.of(), null).statusCode());
        assertEquals(200, core("GET", "/api/host/popups", owner, Map.of(), null).statusCode());
        var denied = core("GET", "/api/popups/" + popup + "/time-slots", member, Map.of(), null);
        assertEquals(403, denied.statusCode()); assertEquals("NOT_ENTERED", JSON.readTree(denied.body()).path("code").asString());
    }
    @Test void committedReservationAndDuplicateCompletionReleaseExactlyOneSlot() throws Exception {
        // Given
        var entry = ready(member); ready(other);
        var started = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        long waiting = user(); long extra = user(); ticket(waiting); ticket(extra);
        long reservation = reserve(member, popup, entry.path("ticketId").asString());
        // When: duplicate durable completion delivery; the queue must verify the committed MySQL result.
        concurrently(8, () -> {
            invoke("queueReservationLifecycle", "reservationCommitted", member, popup,
                    entry.path("ticketId").asString(), entry.path("entryId").asString(), Long.toString(reservation));
            return true;
        });
        tick();
        // Then
        state(member, popup, "RESERVATION_CONFIRMED");
        state(other, popup, "ENTRY_GRANTED"); state(waiting, popup, "QUEUE_READY"); state(extra, popup, "QUEUE_WAITING");
        var late = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        assertEquals(started.path("startedAt"), late.path("startedAt"));
        assertEquals(started.path("expiresAt"), late.path("expiresAt"));
        tick(); state(extra, popup, "QUEUE_WAITING");
    }
    @Test void acceptedReservationInFlightIsProtectedAcrossExpiryAndRetry() throws Exception {
        // Given: production claim entry point, not a test-side pending flag.
        var entry = ready(member); ready(other); long waiting = user(); ticket(waiting);
        CLOCK.set(NOW.plusSeconds(359)); String key = java.util.UUID.randomUUID().toString();
        try (var reservation = new PendingReservationCleanup(entry)) {
            Object claim = invoke("queueReservationLifecycle", "beginReservation", member, popup,
                    entry.path("entryToken").asString(), key, CLOCK.instant());
            assertNotNull(claim);
            assertEquals(claim, invoke("queueReservationLifecycle", "beginReservation", member, popup,
                    entry.path("entryToken").asString(), key, CLOCK.instant()));
            // When: the accepted transaction has no known final result; expiry alone cannot free its slot.
            CLOCK.set(NOW.plusSeconds(360)); tick();
            // Then: the OTHER expired entry frees one slot; one pending claim still occupies the other.
            state(waiting, popup, "QUEUE_READY");
            long extra = user(); ticket(extra); tick(); state(extra, popup, "QUEUE_WAITING");
            error(issue(member, popup), 409, "ALREADY_ENTERED");
            error(issue(member, popup, JSON.writeValueAsString(Map.of("requeueFromTicketId", entry.path("ticketId").asString()))), 409, "ALREADY_ENTERED");
            reservation.complete();
            tick(); state(extra, popup, "QUEUE_READY");
        }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void inFlightReservationRejectsTicketRequestsWithoutChangingEntry(boolean requeue) throws Exception {
        // Given: an accepted reservation is still in flight when its booking deadline arrives.
        var entry = ready(member);
        CLOCK.set(NOW.plusSeconds(359));
        var receivedAt = CLOCK.instant();
        String key = java.util.UUID.randomUUID().toString();
        try (var reservation = new PendingReservationCleanup(entry)) {
            Object claim = invoke("queueReservationLifecycle", "beginReservation", member, popup,
                    entry.path("entryToken").asString(), key, receivedAt);
            assertNotNull(claim);
            var before = state(member, popup, "ENTRY_GRANTED");
            String body = requeue
                    ? JSON.writeValueAsString(Map.of("requeueFromTicketId", entry.path("ticketId").asString()))
                    : "{}";
            // When: repeat either API-07 request before, at, and after the booking deadline.
            for (long seconds : new long[] {359, 360, 361}) {
                CLOCK.set(NOW.plusSeconds(seconds)); tick();
                // Then: a pending reservation remains entered; retries never replace its ticket or entry.
                for (int retry = 0; retry < 2; retry++) error(issue(member, popup, body), 409, "ALREADY_ENTERED");
                var after = state(member, popup, "ENTRY_GRANTED");
                assertEquals(before.path("ticket"), after.path("ticket"));
                for (String field : List.of("entryId", "entryToken", "startedAt", "expiresAt")) {
                    assertEquals(before.path("entry").path(field), after.path("entry").path(field), field);
                }
                assertEquals(claim, invoke("queueReservationLifecycle", "beginReservation", member, popup,
                        entry.path("entryToken").asString(), key, receivedAt));
            }
            assertEquals(2, issued(other, popup).path("ticket").path("number").asLong());
        }
    }

    /** Commit this scenario's reservation even after an assertion fails; keep cleanup failures suppressed on the original failure. */
    private final class PendingReservationCleanup implements AutoCloseable {
        private final String ticketId;
        private final String entryId;
        private Long reservationId;
        private boolean completed;

        PendingReservationCleanup(JsonNode entry) {
            ticketId = entry.path("ticketId").asString();
            entryId = entry.path("entryId").asString();
        }

        void complete() throws Exception {
            if (completed) return;
            if (reservationId == null) reservationId = reserve(member, popup, ticketId);
            invoke("queueReservationLifecycle", "reservationCommitted", member, popup,
                    ticketId, entryId, Long.toString(reservationId));
            assertEquals(0, scalar("SELECT COUNT(*) FROM queue_reservation_claims "
                    + "WHERE member_id=? AND popup_id=? AND ticket_id=? AND entry_id=? AND status='PENDING'",
                    member, popup, ticketId, entryId), "This scenario must not leave a pending reservation claim");
            completed = true;
        }

        @Override public void close() throws Exception { complete(); }
    }
}
