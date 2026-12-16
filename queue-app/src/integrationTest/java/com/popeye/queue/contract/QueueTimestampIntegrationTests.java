package com.popeye.queue.contract;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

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
class QueueTimestampIntegrationTests extends QueueWorkflowSupport {
    @Test void allApiTimestampsTruncateFractionsAndRetriesKeepOriginalDeadlines() throws Exception {
        // Given: distinct fractional instants exercise every timestamp returned by API-06 through API-10.
        Instant issuedAt = NOW.plusNanos(987654321);
        Instant calledAt = NOW.plusSeconds(1).plusNanos(876543219);
        Instant enteredAt = NOW.plusSeconds(2).plusNanos(765432198);
        Instant startedAt = NOW.plusSeconds(3).plusNanos(654321987);
        CLOCK.set(issuedAt);
        var firstTicket = issued(member, popup).path("ticket");
        String ticket = firstTicket.path("ticketId").asString();
        time(firstTicket, "issuedAt", issuedAt);
        CLOCK.set(NOW.plusNanos(999999999));
        assertEquals(firstTicket, success(issue(member, popup), 200, "QUEUE_WAITING").path("ticket"));
        CLOCK.set(calledAt); tick();
        var called = state(member, popup, "QUEUE_READY").path("ticket");
        time(called, "issuedAt", issuedAt);
        time(called, "calledAt", calledAt);
        time(called, "entryDeadlineAt", calledAt.plusSeconds(180));
        var snapshot = success(snapshot(popup), 200, "QUEUE_STATUS");
        time(snapshot, "observedAt", calledAt);
        CLOCK.set(enteredAt);
        var entry = granted(member, popup, ticket);
        time(entry, "enteredAt", enteredAt); time(entry, "autoStartsAt", enteredAt.plusSeconds(60));
        // When: explicit start occurs before automatic start, followed by later retries of all reads.
        CLOCK.set(startedAt);
        var started = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        time(started, "startedAt", startedAt); time(started, "expiresAt", startedAt.plusSeconds(300));
        assertEquals(300, started.path("remainingSeconds").asInt());
        CLOCK.set(NOW.plusSeconds(4).plusNanos(200000000));
        // Then: remaining time uses the original fractional deadline, not the truncated response strings.
        var retry = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        assertEquals(300, retry.path("remainingSeconds").asInt());
        assertEquals(started.path("startedAt"), retry.path("startedAt"));
        assertEquals(started.path("expiresAt"), retry.path("expiresAt"));
        var restored = state(member, popup, "ENTRY_GRANTED");
        assertEquals(called, restored.path("ticket"));
        var reentered = granted(member, popup, ticket);
        for (var data : List.of(restored.path("entry"), reentered)) {
            for (String field : List.of("entryId", "entryToken", "enteredAt", "autoStartsAt")) {
                assertEquals(entry.path(field), data.path(field), field);
            }
            assertEquals(started.path("startedAt"), data.path("startedAt"));
            assertEquals(started.path("expiresAt"), data.path("expiresAt"));
            assertEquals(300, data.path("remainingSeconds").asInt());
        }
        assertEquals(snapshot, success(snapshot(popup), 200, "QUEUE_STATUS"));
        CLOCK.set(startedAt.plusSeconds(1));
        assertEquals(299, success(start(member, popup, entry.path("entryToken").asString()), 200,
                "ENTRY_STARTED").path("remainingSeconds").asInt());
    }

    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void fractionalCallDeadlineUsesNanosecondsDespiteWholeSecondResponses(long offset) throws Exception {
        // Given
        Instant calledAt = NOW.plusNanos(876543219);
        CLOCK.set(calledAt); String ticket = ticket(member); tick();
        var called = state(member, popup, "QUEUE_READY").path("ticket");
        time(called, "calledAt", calledAt); time(called, "entryDeadlineAt", calledAt.plusSeconds(180));
        // When
        CLOCK.set(calledAt.plusSeconds(180).plusNanos(offset));
        // Then: the displayed second alone must not expire the ticket early.
        if (offset < 0) granted(member, popup, ticket);
        else error(enter(member, popup, ticket), 409, "TURN_MISSED");
    }

    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void fractionalAutoStartPreservesOriginalDeadlineWithoutWorkerTicks(long offset) throws Exception {
        // Given
        Instant enteredAt = NOW.plusNanos(987654321);
        CLOCK.set(enteredAt); var entry = ready(member);
        // When
        CLOCK.set(enteredAt.plusSeconds(60).plusNanos(offset));
        var restored = state(member, popup, "ENTRY_GRANTED").path("entry");
        // Then
        time(restored, "enteredAt", enteredAt); time(restored, "autoStartsAt", enteredAt.plusSeconds(60));
        if (offset < 0) {
            for (String field : List.of("startedAt", "expiresAt", "remainingSeconds")) assertTrue(restored.path(field).isNull());
        } else {
            time(restored, "startedAt", enteredAt.plusSeconds(60));
            time(restored, "expiresAt", enteredAt.plusSeconds(360));
            assertEquals(300, restored.path("remainingSeconds").asInt());
            CLOCK.set(enteredAt.plusSeconds(61).plusNanos(1));
            var late = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
            assertEquals(restored.path("startedAt"), late.path("startedAt"));
            assertEquals(restored.path("expiresAt"), late.path("expiresAt"));
            assertEquals(299, late.path("remainingSeconds").asInt());
        }
    }

    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void fractionalBookingDeadlineExpiresAtExactNanosecondAndCeilsRemainingTime(long offset) throws Exception {
        // Given
        CLOCK.set(NOW.plusNanos(987654321)); var entry = ready(member);
        Instant startedAt = NOW.plusSeconds(1).plusNanos(654321987);
        CLOCK.set(startedAt);
        var first = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        // When
        CLOCK.set(startedAt.plusSeconds(300).plusNanos(offset));
        // Then
        if (offset < 0) {
            var retry = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
            assertEquals(first.path("startedAt"), retry.path("startedAt"));
            assertEquals(first.path("expiresAt"), retry.path("expiresAt"));
            assertEquals(1, retry.path("remainingSeconds").asInt());
            assertEquals(1, state(member, popup, "ENTRY_GRANTED").path("entry").path("remainingSeconds").asInt());
        } else {
            state(member, popup, "ENTRY_EXPIRED");
            error(start(member, popup, entry.path("entryToken").asString()), 403, "ENTRY_EXPIRED");
            error(enter(member, popup, entry.path("ticketId").asString()), 403, "ENTRY_EXPIRED");
            error(issue(member, popup), 403, "ENTRY_EXPIRED");
        }
    }

    private static void time(JsonNode data, String field, Instant original) {
        assertEquals(original.truncatedTo(ChronoUnit.SECONDS), instant(data, field), field);
    }
}
