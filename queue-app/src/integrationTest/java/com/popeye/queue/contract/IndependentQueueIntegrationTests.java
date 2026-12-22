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
}
