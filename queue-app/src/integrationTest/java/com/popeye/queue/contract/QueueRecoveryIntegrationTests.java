package com.popeye.queue.contract;

import java.util.Map;
import java.util.UUID;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class QueueRecoveryIntegrationTests extends QueueWorkflowSupport {
    @ParameterizedTest @ValueSource(strings = {"QUEUE_WAITING", "QUEUE_READY", "ENTERED", "STARTED"})
    void retainedRedisDataStillRequiresManualNewGenerationAndInvalidatesOldRights(String phase) throws Exception {
        // Given: real state in the nonpersistent Redis process, with enough time left for a short outage.
        CLOCK.set(NOW.plusNanos(987654321));
        String ticket = ticket(member); ticket(other);
        String code = "QUEUE_WAITING";
        String token = null;
        if (!phase.equals("QUEUE_WAITING")) {
            CLOCK.set(NOW.plusSeconds(1).plusNanos(876543219)); tick(); code = "QUEUE_READY";
        }
        if (phase.equals("ENTERED") || phase.equals("STARTED")) {
            CLOCK.set(NOW.plusSeconds(2).plusNanos(765432198));
            token = granted(member, popup, ticket).path("entryToken").asString(); code = "ENTRY_GRANTED";
        }
        if (phase.equals("STARTED")) {
            CLOCK.set(NOW.plusSeconds(3).plusNanos(654321987));
            success(start(member, popup, token), 200, "ENTRY_STARTED");
        }
        state(member, popup, code);
        state(other, popup, phase.equals("QUEUE_WAITING") ? "QUEUE_WAITING" : "QUEUE_READY");
        success(snapshot(popup), 200, "QUEUE_STATUS");
        String generation = generation();
        assertEquals(generation, servers().redis("GET", "{popeye-queue}:generation"));
        // When: a timeout pauses admission, while the same Redis process retains its data.
        servers().pauseRedis();
        try {
            error(me(member, popup), 503, "SERVICE_BUSY");
        } finally { servers().unpauseRedis(); }
        CLOCK.set(CLOCK.instant().plusSeconds(5));
        try {
            assertEquals(generation, servers().redis("GET", "{popeye-queue}:generation"),
                    "Unpausing the live Redis process must retain its generation marker");
            // Then: transport recovery alone cannot reopen any queue operation.
            for (int retry = 0; retry < 2; retry++) {
                error(issue(other, popup), 503, "SERVICE_BUSY");
                error(me(member, popup), 503, "SERVICE_BUSY");
                error(snapshot(popup), 503, "SERVICE_BUSY");
                error(enter(member, popup, ticket), 503, "SERVICE_BUSY");
                error(start(member, popup, token), 503, "SERVICE_BUSY");
            }
            assertEquals(generation, generation(), "Transport recovery must not automatically create a generation");
            resume();
            assertNotEquals(generation, generation(), "Manual resume always starts a new generation, even with retained data");
            state(member, popup, "NOT_QUEUED"); state(other, popup, "NOT_QUEUED");
            assertEquals(0, success(snapshot(popup), 200, "QUEUE_STATUS").path("currentEntryNumber").asLong());
            error(enter(member, popup, ticket), 403, "NO_TICKET");
            error(issue(member, popup, JSON.writeValueAsString(Map.of("requeueFromTicketId", ticket))), 409, "QUEUE_TICKET_CHANGED");
            if (token != null) {
                error(start(member, popup, token), 403, "NOT_ENTERED");
            }
            var fresh = issued(member, popup).path("ticket");
            assertEquals(1, fresh.path("number").asLong());
            assertNotEquals(ticket, fresh.path("ticketId").asString());
            assertEquals(2, issued(other, popup).path("ticket").path("number").asLong());
            tick();
            var freshEntry = granted(member, popup, fresh.path("ticketId").asString());
            if (token != null) assertNotEquals(token, freshEntry.path("entryToken").asString());
        } finally { resume(); }
    }
    @Test void redisOutageFailsClosedWithoutMakingQueueStatusLookEmpty() throws Exception {
        // Given
        var entry = ready(member);
        // When
        servers().stopRedis();
        try {
            // Then
            error(issue(other, popup), 503, "SERVICE_BUSY");
            error(me(other, popup), 503, "SERVICE_BUSY");
            error(snapshot(popup), 503, "SERVICE_BUSY");
            error(start(member, popup, entry.path("entryToken").asString()), 503, "SERVICE_BUSY");
            assertEquals(200, core("GET", "/api/popups/" + popup, 0, Map.of(), null).statusCode());
        } finally { servers().startRedis(); resume(); }
    }
    @Test void redisDataLossRequiresManualResumeAndInvalidatesOldTicketsAndTokens() throws Exception {
        // Given
        var entry = ready(member); String oldTicket = entry.path("ticketId").asString();
        String generation = generation();
        assertTrue((Long) servers().redis("DBSIZE") > 0, "The real production flow must persist queue state in Redis");
        // When
        servers().loseRedis();
        // Then: a TCP reconnect is insufficient to reopen admission.
        error(issue(other, popup), 503, "SERVICE_BUSY");
        error(start(member, popup, entry.path("entryToken").asString()), 503, "SERVICE_BUSY");
        assertEquals(generation, generation(), "Data loss must not automatically start a new generation");
        resume();
        assertNotEquals(generation, generation(), "Manual resume after data loss must create a new generation");
        error(enter(member, popup, oldTicket), 403, "NO_TICKET");
        error(start(member, popup, entry.path("entryToken").asString()), 403, "NOT_ENTERED");
        error(issue(member, popup, JSON.writeValueAsString(Map.of("requeueFromTicketId", oldTicket))), 409, "QUEUE_TICKET_CHANGED");
        var issued = issued(member, popup);
        String newTicket = issued.path("ticket").path("ticketId").asString();
        assertEquals(1, issued.path("ticket").path("number").asLong());
        assertNotEquals(oldTicket, newTicket); tick();
        var fresh = granted(member, popup, newTicket);
        assertNotEquals(entry.path("entryId"), fresh.path("entryId"));
        assertNotEquals(entry.path("entryToken"), fresh.path("entryToken"));
    }
    @Test void confirmedReservationSurvivesRedisLossAndCannotBeBookedAgainAfterResume() throws Exception {
        // Given
        var entry = ready(member); long reservation = reserve(member, popup, entry.path("ticketId").asString());
        // When
        servers().loseRedis();
        // Then: MySQL reservation read remains available without any entry token.
        assertEquals(200, core("GET", "/api/reservations/" + reservation, member, Map.of(), null).statusCode());
        assertEquals(1, scalar("SELECT COUNT(*) FROM reservations WHERE id=?", reservation));
        resume();
        assertEquals(Long.toString(reservation), state(member, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        error(issue(member, popup), 409, "ALREADY_RESERVED");
    }
    @Test void delayedCompletionFromAnOldGenerationCannotFreeANewGenerationsSlot() throws Exception {
        // Given
        var old = ready(member); long reservation = reserve(member, popup, old.path("ticketId").asString());
        servers().loseRedis(); resume();
        long one = user(); long two = user(); long three = user(); ticket(one); ticket(two); ticket(three); tick();
        // When
        invoke("queueReservationLifecycle", "reservationCommitted", member, popup,
                old.path("ticketId").asString(), old.path("entryId").asString(), Long.toString(reservation));
        tick();
        // Then
        state(one, popup, "QUEUE_READY"); state(two, popup, "QUEUE_READY"); state(three, popup, "QUEUE_WAITING");
    }
    private String generation() throws Exception {
        try (var connection = servers().connection(); var statement = connection.prepareStatement("SELECT generation FROM queue_control WHERE id=1");
                var result = statement.executeQuery()) {
            assertTrue(result.next()); return result.getString(1);
        }
    }
}
