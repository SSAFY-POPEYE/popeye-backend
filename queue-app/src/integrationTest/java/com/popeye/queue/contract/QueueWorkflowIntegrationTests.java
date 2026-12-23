package com.popeye.queue.contract;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class QueueWorkflowIntegrationTests extends QueueWorkflowSupport {
    @Test void publicSnapshotIgnoresInvalidBearerAndReturnsNotFoundForAbsentPopup() throws Exception {
        // Given: the real core is running, and the requested popup is absent from its MySQL database.
        assertEquals(200, core("GET", "/api/popups/" + popup, 0, Map.of(), null).statusCode());
        assertEquals(0, scalar("SELECT COUNT(*) FROM popups WHERE id=?", Long.MAX_VALUE));
        // When / Then
        error(mvc.perform(route("GET", "/api/popups/" + Long.MAX_VALUE + "/queue/status")
                .header("Authorization", "Bearer invalid")), 404, "POPUP_NOT_FOUND");
    }
    @Test void publicSnapshotReturnsServiceBusyWhenCoreLookupIsUnavailable() throws Exception {
        // Given: start with a reachable real core before simulating a connection failure.
        assertEquals(200, core("GET", "/api/popups/" + popup, 0, Map.of(), null).statusCode());
        stopCore();
        try {
            // When / Then: even an absent ID cannot be reported as not found without a successful lookup.
            error(mvc.perform(route("GET", "/api/popups/" + Long.MAX_VALUE + "/queue/status")
                    .header("Authorization", "Bearer invalid")), 503, "SERVICE_BUSY");
        } finally { ensureCore(); }
    }
    @Test void readingUnqueuedStateDoesNotIssueTicketEnterOrStartTimer() throws Exception {
        // Given / When
        for (int index = 0; index < 3; index++) {
            var data = state(member, popup, "NOT_QUEUED");
            // Then
            for (String field : List.of("ticket", "entry", "reservationId")) assertTrue(data.path(field).isNull());
        }
        assertEquals(1, issued(member, popup).path("ticket").path("number").asLong());
    }
    @Test void duplicateIssueKeepsTicketNumberAndAllDeadlines() throws Exception {
        // Given
        var first = issued(member, popup).path("ticket"); CLOCK.set(NOW.plusSeconds(1));
        // When
        var again = success(issue(member, popup), 200, "QUEUE_WAITING");
        // Then
        assertEquals(first, again.path("ticket"));
        assertEquals(first, state(member, popup, "QUEUE_WAITING").path("ticket"));
        assertEquals(2, issued(other, popup).path("ticket").path("number").asLong());
    }
    @Test void concurrentDuplicateIssueCreatesExactlyOneTicket() throws Exception {
        // Given / When
        var results = concurrently(16, () -> issue(member, popup).andReturn());
        // Then
        assertEquals(1, results.stream().filter(result -> result.getResponse().getStatus() == 201).count());
        var ids = new HashSet<String>();
        for (var result : results) {
            assertTrue(List.of(200, 201).contains(result.getResponse().getStatus()));
            ids.add(JSON.readTree(result.getResponse().getContentAsString()).path("data").path("ticket").path("ticketId").asString());
        }
        assertEquals(1, ids.size());
        assertEquals(2, issued(other, popup).path("ticket").path("number").asLong());
    }
    @Test void concurrentDifferentMembersReceiveUniqueContiguousNumbersAndUniqueIds() throws Exception {
        // Given
        var users = new java.util.ArrayList<Long>(); for (int index = 0; index < 12; index++) users.add(user());
        var index = new AtomicInteger();
        // When
        var results = concurrently(12, () -> issued(users.get(index.getAndIncrement()), popup).path("ticket"));
        // Then
        assertEquals(12, results.stream().map(ticket -> ticket.path("ticketId").asString()).distinct().count());
        assertEquals(java.util.stream.LongStream.rangeClosed(1, 12).boxed().toList(),
                results.stream().map(ticket -> ticket.path("number").asLong()).sorted().toList());
    }
    @ParameterizedTest @ValueSource(longs = {-1, 0})
    void bookingOpenBoundaryUsesServerTime(long offset) throws Exception {
        // Given
        long id = popup(NOW, NOW.plusSeconds(86400), "ENABLED", 0); CLOCK.set(NOW.plusNanos(offset));
        // When / Then
        if (offset < 0) error(issue(member, id), 403, "QUEUE_NOT_OPEN"); else issued(member, id);
    }
    @ParameterizedTest @ValueSource(strings = {"DISABLED", "ENDED", "ABSENT"})
    void nonexistentHiddenAndEndedPopupsHaveTheSameNotFoundError(String kind) throws Exception {
        // Given
        long id = kind.equals("ABSENT") ? Long.MAX_VALUE : popup(NOW.minusSeconds(1),
                kind.equals("ENDED") ? NOW : NOW.plusSeconds(86400), kind.equals("DISABLED") ? kind : "ENABLED", 0);
        // When / Then
        error(me(member, id), 404, "POPUP_NOT_FOUND");
        error(issue(member, id), 404, "POPUP_NOT_FOUND");
        error(snapshot(id), 404, "POPUP_NOT_FOUND");
        error(enter(member, id, UUID.randomUUID().toString()), 404, "POPUP_NOT_FOUND");
    }
    @Test void soldOutDoesNotBlockIssuingCallingOrAdmission() throws Exception {
        // Given
        long soldOut = popup(NOW.minusSeconds(1), NOW.plusSeconds(86400), "ENABLED", 2);
        String ticket = issued(member, soldOut).path("ticket").path("ticketId").asString();
        // When / Then
        tick(); granted(member, soldOut, ticket);
    }
    @Test void ticketAndEntryArePrivateToTheAuthenticatedMember() throws Exception {
        // Given
        String ticket = ticket(member);
        // When / Then
        error(enter(other, popup, ticket), 403, "NO_TICKET");
        state(other, popup, "NOT_QUEUED");
        tick(); var entry = granted(member, popup, ticket);
        error(start(other, popup, entry.path("entryToken").asString()), 403, "NOT_ENTERED");
    }
    @Test void waitingTicketCannotEnterBeforeBeingCalledAndPublicQueriesCannotCallIt() throws Exception {
        // Given
        String ticket = ticket(member);
        // When / Then
        for (int index = 0; index < 3; index++) snapshot(popup).andExpect(status().isOk());
        error(enter(member, popup, ticket), 403, "NOT_YOUR_TURN");
        assertTrue(state(member, popup, "QUEUE_WAITING").path("ticket").path("calledAt").isNull());
    }
    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void callGraceHasAnInclusiveExpiryBoundary(long nanos) throws Exception {
        // Given
        String ticket = ticket(member); tick();
        var called = state(member, popup, "QUEUE_READY").path("ticket");
        assertEquals(NOW, instant(called, "calledAt"));
        assertEquals(NOW.plusSeconds(180), instant(called, "entryDeadlineAt"));
        CLOCK.set(NOW.plusSeconds(180).plusNanos(nanos));
        // When / Then
        if (nanos < 0) granted(member, popup, ticket);
        else {
            error(enter(member, popup, ticket), 409, "TURN_MISSED");
            state(member, popup, "TURN_MISSED"); error(issue(member, popup), 409, "TURN_MISSED");
        }
    }
    @Test void concurrentEntryRetriesKeepOneEntryTokenAndInitialTimes() throws Exception {
        // Given
        String ticket = ticket(member); tick();
        // When
        var entries = concurrently(12, () -> granted(member, popup, ticket));
        // Then
        assertEquals(1, entries.stream().map(entry -> entry.path("entryId").asString()).distinct().count());
        assertEquals(1, entries.stream().map(entry -> entry.path("entryToken").asString()).distinct().count());
        for (var entry : entries) {
            assertEquals(NOW, instant(entry, "enteredAt"));
            for (String field : List.of("startedAt", "expiresAt", "remainingSeconds")) assertTrue(entry.path(field).isNull());
        }
        CLOCK.set(NOW.plusSeconds(181));
        var again = granted(member, popup, ticket); // Grace applies only to the first entry.
        assertEquals(entries.getFirst().path("entryId"), again.path("entryId"));
        assertEquals(NOW.plusSeconds(60), instant(again, "startedAt"));
        assertEquals(NOW.plusSeconds(360), instant(again, "expiresAt"));
        error(issue(member, popup), 409, "ALREADY_ENTERED");
    }
    @Test void meRedeliversTheSamePrivateEntryWithoutStartingOrExtendingIt() throws Exception {
        // Given
        var entry = ready(member); CLOCK.set(NOW.plusSeconds(20));
        // When
        var restored = state(member, popup, "ENTRY_GRANTED").path("entry");
        // Then
        entryShape(restored, popup, entry.path("ticketId").asString());
        for (String field : List.of("entryId", "entryToken", "enteredAt", "autoStartsAt")) assertEquals(entry.path(field), restored.path(field));
        assertTrue(restored.path("startedAt").isNull());
        state(other, popup, "NOT_QUEUED");
    }
    @Test void firstRenderingNotificationStartsFiveMinutesAndRetriesDoNotExtendIt() throws Exception {
        // Given
        var entry = ready(member); CLOCK.set(NOW.plusSeconds(25));
        // When
        var first = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        // Then
        assertEquals(5, first.size()); assertEquals(entry.path("entryId"), first.path("entryId"));
        assertEquals(NOW.plusSeconds(25), instant(first, "startedAt"));
        assertEquals(NOW.plusSeconds(325), instant(first, "expiresAt"));
        assertEquals(300, first.path("remainingSeconds").asInt());
        CLOCK.set(NOW.plusSeconds(26).plusMillis(200));
        var again = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
        assertEquals(first.path("startedAt"), again.path("startedAt"));
        assertEquals(first.path("expiresAt"), again.path("expiresAt"));
        assertEquals(299, again.path("remainingSeconds").asInt());
    }
    @Test void concurrentStartNotificationsHaveOneImmutableStartAndDeadline() throws Exception {
        // Given
        var entry = ready(member); CLOCK.set(NOW.plusSeconds(25));
        // When
        var results = concurrently(12, () -> success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED"));
        // Then
        for (var result : results) {
            assertEquals(NOW.plusSeconds(25), instant(result, "startedAt"));
            assertEquals(NOW.plusSeconds(325), instant(result, "expiresAt"));
        }
    }
    @ParameterizedTest @ValueSource(longs = {59, 60, 61, 100})
    void missingRenderNotificationUsesOriginalAutoStartEvenWithoutWorkerTicks(long elapsed) throws Exception {
        // Given
        var entry = ready(member); CLOCK.set(NOW.plusSeconds(elapsed));
        // When
        var restored = state(member, popup, "ENTRY_GRANTED").path("entry");
        // Then
        if (elapsed < 60) assertTrue(restored.path("startedAt").isNull());
        else {
            assertEquals(NOW.plusSeconds(60), instant(restored, "startedAt"));
            assertEquals(NOW.plusSeconds(360), instant(restored, "expiresAt"));
            assertEquals(360 - elapsed, restored.path("remainingSeconds").asLong());
            var late = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
            assertEquals(restored.path("expiresAt"), late.path("expiresAt"));
        }
    }
    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void bookingExpiryCannotBeExtendedOrReentered(long nanos) throws Exception {
        // Given
        var entry = ready(member); CLOCK.set(NOW.plusSeconds(360).plusNanos(nanos));
        // When / Then
        if (nanos < 0) {
            var started = success(start(member, popup, entry.path("entryToken").asString()), 200, "ENTRY_STARTED");
            assertEquals(1, started.path("remainingSeconds").asInt());
        } else {
            state(member, popup, "ENTRY_EXPIRED");
            error(start(member, popup, entry.path("entryToken").asString()), 403, "ENTRY_EXPIRED");
            error(enter(member, popup, entry.path("ticketId").asString()), 403, "ENTRY_EXPIRED");
            error(issue(member, popup), 403, "ENTRY_EXPIRED");
        }
    }
    @Test void startRequiresValidTokenBoundToPopupAndEntry() throws Exception {
        // Given
        var entry = ready(member); long another = popup(NOW.minusSeconds(1), NOW.plusSeconds(86400), "ENABLED", 0);
        // When / Then
        error(start(member, popup, null), 403, "NOT_ENTERED");
        error(start(member, popup, "forged-token"), 403, "NOT_ENTERED");
        error(start(member, another, entry.path("entryToken").asString()), 403, "NOT_ENTERED");
    }
    @Test void explicitRequeueIsAtomicAndOldRequestNeverCreatesAThirdTicket() throws Exception {
        // Given
        String old = ticket(member); tick(); CLOCK.set(NOW.plusSeconds(180));
        String body = JSON.writeValueAsString(Map.of("requeueFromTicketId", old));
        // When
        var results = concurrently(12, () -> issue(member, popup, body).andReturn());
        // Then
        assertEquals(1, results.stream().filter(result -> result.getResponse().getStatus() == 201).count());
        var tickets = new HashSet<String>();
        for (var result : results) {
            assertTrue(List.of(200, 201).contains(result.getResponse().getStatus()));
            tickets.add(JSON.readTree(result.getResponse().getContentAsString()).path("data").path("ticket").path("ticketId").asString());
        }
        assertEquals(1, tickets.size()); assertFalse(tickets.contains(old));
        String successor = tickets.iterator().next();
        assertEquals(successor, state(member, popup, "QUEUE_WAITING").path("ticket").path("ticketId").asString());
        error(enter(member, popup, old), 409, "QUEUE_TICKET_CHANGED");
        tick(); CLOCK.set(NOW.plusSeconds(360));
        error(issue(member, popup, body), 409, "TURN_MISSED");
        assertEquals(successor, state(member, popup, "TURN_MISSED").path("ticket").path("ticketId").asString());
        assertEquals(3, issued(other, popup).path("ticket").path("number").asLong());
    }
    @Test void foreignRequeuePointerDoesNotReplaceCurrentTicket() throws Exception {
        // Given
        String own = ticket(member); String foreign = ticket(other);
        // When / Then
        error(issue(member, popup, JSON.writeValueAsString(Map.of("requeueFromTicketId", foreign))), 409, "QUEUE_TICKET_CHANGED");
        assertEquals(own, state(member, popup, "QUEUE_WAITING").path("ticket").path("ticketId").asString());
    }
    @Test void publicSnapshotHasExactFieldsAndSharedCachePolicyWithoutPrivateData() throws Exception {
        // Given
        var before = success(snapshot(popup), 200, "QUEUE_STATUS"); assertEquals(0, before.path("currentEntryNumber").asLong());
        ticket(member); ticket(other); tick();
        // When
        var actions = snapshot(popup); var data = success(actions, 200, "QUEUE_STATUS");
        // Then
        assertEquals(3, data.size()); assertEquals(Long.toString(popup), data.path("popupId").asString());
        assertEquals(2, data.path("currentEntryNumber").asLong()); instant(data, "observedAt");
        actions.andExpect(header().string("Cache-Control", "public, max-age=1, stale-while-revalidate=1, stale-if-error=0"));
        String vary = actions.andReturn().getResponse().getHeader("Vary");
        assertTrue(vary == null || !vary.toLowerCase().contains("authorization"));
        assertFalse(data.has("entryToken")); assertFalse(data.has("ticket"));
    }
    @Test void publicSnapshotIsTheSameForDifferentCredentialsAndKeepsObservedAt() throws Exception {
        // Given
        ticket(member); tick(); var first = success(snapshot(popup), 200, "QUEUE_STATUS");
        // When: no worker tick or snapshot publication occurs between these requests.
        CLOCK.set(NOW.plusMillis(500));
        var other = success(mvc.perform(route("GET", "/api/popups/" + popup + "/queue/status")
                .header("Authorization", "Bearer invalid").cookie(new jakarta.servlet.http.Cookie("session", "untrusted"))), 200, "QUEUE_STATUS");
        // Then
        assertEquals(first, other);
    }
    @Test void confirmedReservationWinsOverExpiredEntryAndDuplicateIssuance() throws Exception {
        // Given
        var entry = ready(member); long reservation = reserve(member, popup, entry.path("ticketId").asString());
        CLOCK.set(NOW.plusSeconds(361));
        // When / Then
        assertEquals(Long.toString(reservation), state(member, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        error(issue(member, popup), 409, "ALREADY_RESERVED");
        var late = success(enter(member, popup, entry.path("ticketId").asString()), 200, "RESERVATION_CONFIRMED");
        assertEquals(1, late.size()); assertEquals(Long.toString(reservation), late.path("reservationId").asString());
        assertEquals(1, scalar("SELECT COUNT(*) FROM reservations WHERE user_id=? AND popup_id=?", member, popup));
    }
    @Test void confirmedReservationIsRecognisedEvenWithoutRedisTicketOrCompletionNotification() throws Exception {
        // Given
        long id = reserve(member, popup, UUID.randomUUID().toString());
        // When / Then
        assertEquals(Long.toString(id), state(member, popup, "RESERVATION_CONFIRMED").path("reservationId").asString());
        error(issue(member, popup), 409, "ALREADY_RESERVED");
    }
}
