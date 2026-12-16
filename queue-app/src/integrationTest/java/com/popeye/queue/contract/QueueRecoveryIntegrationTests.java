package com.popeye.queue.contract;

import java.util.Map;
import java.util.UUID;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class QueueRecoveryIntegrationTests extends QueueWorkflowSupport {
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
        assertTrue((Long) servers().redis("DBSIZE") > 0, "The real production flow must persist queue state in Redis");
        // When
        servers().loseRedis();
        // Then: a TCP reconnect is insufficient to reopen admission.
        error(issue(other, popup), 503, "SERVICE_BUSY");
        error(start(member, popup, entry.path("entryToken").asString()), 503, "SERVICE_BUSY");
        resume();
        error(enter(member, popup, oldTicket), 403, "NO_TICKET");
        error(start(member, popup, entry.path("entryToken").asString()), 403, "NOT_ENTERED");
        error(issue(member, popup, JSON.writeValueAsString(Map.of("requeueFromTicketId", oldTicket))), 409, "QUEUE_TICKET_CHANGED");
        String newTicket = ticket(member); assertNotEquals(oldTicket, newTicket); tick();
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
}
