package com.popeye.queue;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

@Service
public class QueueService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneId.of("Asia/Seoul"));
    @Autowired private MeterRegistry meters = new SimpleMeterRegistry();
    @org.springframework.beans.factory.annotation.Value("${popeye.queue.independent:false}")
    private boolean independent;
    private final CoreQueueClient core;
    private final QueueStore store;
    private final Clock clock;
    private final QueueSettings settings;

    public QueueService(CoreQueueClient core, QueueStore store, @Qualifier("applicationClock") Clock clock, QueueSettings settings) {
        this.core = core; this.store = store; this.clock = clock; this.settings = settings;
    }

    public record Reply(String code, Object data) {}
    public record Outcome(int status, Reply reply) {}
    public record Ticket(String ticketId, long number, String issuedAt, String calledAt, String entryDeadlineAt) {}
    public record Entry(String popupId, String entryId, String ticketId, String entryToken, String enteredAt,
                        String autoStartsAt, String startedAt, String expiresAt, Long remainingSeconds, String serverTime) {}
    public record State(String popupId, Ticket ticket, Entry entry, String reservationId, String serverTime) {}
    public record Started(String entryId, String startedAt, String expiresAt, Long remainingSeconds, String serverTime) {}
    public record Snapshot(String popupId, long currentEntryNumber, String observedAt) {}

    public Reply me(long member, long popup) {
        Instant now = clock.instant();
        if (independent) {
            var result = store.independent("inspect", member, popup, now, Map.of());
            return result.has("reservationId") ? confirmedState(popup, result.path("reservationId").asString(), now)
                    : state(result, popup, now);
        }
        var context = context("me", member, popup, now);
        String reservation = reservation(context);
        if (reservation != null) return confirmedState(popup, reservation, now);
        var result = execute(context, "inspect", member, popup, now, Map.of());
        return state(result, popup, now);
    }

    public Outcome issue(long member, long popup, String pointer) {
        Instant now = clock.instant();
        if (independent) {
            var result = store.independent("issue", member, popup, now,
                    Map.of("newTicketId", UUID.randomUUID().toString(), "pointer", pointer == null ? "" : pointer));
            return new Outcome(result.path("status").asInt(), state(result, popup, now));
        }
        var context = context("issue", member, popup, now);
        if (reservation(context) != null) throw new QueueFailure(409, "ALREADY_RESERVED");
        var source = context.path("popup");
        Instant opens = Instant.parse(source.path("opensAt").asString());
        if (now.isBefore(opens)) throw new QueueFailure(403, "QUEUE_NOT_OPEN");
        if (settings.globalCapacity() < 1 || settings.popupCapacity() < 1 || settings.callBatchSize() < 1) throw QueueFailure.busy();
        Instant ends = Instant.parse(source.path("endsAt").asString());
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("newTicketId", UUID.randomUUID().toString()); extra.put("pointer", pointer == null ? "" : pointer);
        extra.put("openSec", opens.getEpochSecond()); extra.put("openNano", opens.getNano());
        extra.put("endSec", ends.getEpochSecond()); extra.put("endNano", ends.getNano());
        var result = execute(context, "issue", member, popup, now, extra);
        return new Outcome(result.path("status").asInt(), state(result, popup, now));
    }

    public Reply snapshot(long popup) {
        Instant now = clock.instant();
        var result = independent ? store.independent("snapshot", 0, popup, now, Map.of()) : httpSnapshot(popup, now);
        return new Reply("QUEUE_STATUS", new Snapshot(Long.toString(popup), result.path("number").asLong(),
                formatTime(Instant.ofEpochSecond(result.path("observedSec").asLong(), result.path("observedNano").asInt()))));
    }

    private JsonNode httpSnapshot(long popup, Instant now) {
        var context = context("snapshot", popup, now);
        Instant opens = Instant.parse(context.path("popup").path("opensAt").asString());
        Instant ends = Instant.parse(context.path("popup").path("endsAt").asString());
        return execute(context, "snapshot", 0, popup, now, Map.of("openSec", opens.getEpochSecond(),
                "openNano", opens.getNano(), "endSec", ends.getEpochSecond(), "endNano", ends.getNano()));
    }

    public Reply enter(long member, long popup, String ticketId) {
        Instant now = clock.instant();
        var context = independent ? null : context("enter", member, popup, now);
        if (context != null && reservation(context) != null) return confirmedEntry(reservation(context));
        byte[] secret = new byte[32]; RANDOM.nextBytes(secret);
        var extra = Map.<String, Object>of("ticketId", ticketId, "newEntryId", UUID.randomUUID().toString(),
                "newEntryToken", Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
        var result = independent ? store.independent("enter", member, popup, now, extra)
                : execute(context, "enter", member, popup, now, extra);
        if (result.has("reservationId")) return confirmedEntry(result.path("reservationId").asString());
        return new Reply("ENTRY_GRANTED", entry(result.path("ticket"), popup, now));
    }

    private Reply confirmedEntry(String id) {
        return new Reply("RESERVATION_CONFIRMED", Map.of("reservationId", id));
    }

    public Reply start(long member, long popup, String token) {
        Instant now = clock.instant();
        var extra = Map.<String, Object>of("token", token == null ? "" : token);
        var result = independent ? store.independent("start", member, popup, now, extra)
                : execute(context("start", popup, now), "start", member, popup, now, extra);
        var entry = entry(result.path("ticket"), popup, now);
        return new Reply("ENTRY_STARTED", new Started(entry.entryId(), entry.startedAt(), entry.expiresAt(),
                entry.remainingSeconds(), entry.serverTime()));
    }

    record EntryAccess(String ticketId, Instant expiresAt) {}
    record ReservationClaim(String claimId, String ticketId, String entryId, Instant receivedAt) {}

    EntryAccess verify(long member, long popup, String token) {
        Instant observedAt = clock.instant();
        var context = context("verify", popup, observedAt);
        var ticket = execute(context, "verify", member, popup, observedAt,
                Map.of("token", token == null ? "" : token)).path("ticket");
        var expires = ticket.has("expireSec") ? instant(ticket, "expireSec", "startNano") : null;
        return new EntryAccess(ticket.path("id").asString(), expires);
    }

    ReservationClaim begin(long member, long popup, String token, String requestKey, Instant receivedAt) {
        var context = context("begin", popup, receivedAt);
        // Reject stale delivery before the old request can create another Redis claim.
        long processingSeconds = context.path("claimProcessingSeconds").asLong(0);
        if (processingSeconds > 0 && !clock.instant().isBefore(
                receivedAt.truncatedTo(ChronoUnit.MICROS).plusSeconds(processingSeconds))) {
            throw QueueFailure.busy();
        }
        var result = execute(context, "begin", member, popup, receivedAt,
                Map.of("token", token == null ? "" : token, "requestKey", requestKey, "claimId", UUID.randomUUID().toString()));
        Map<String, Object> body = new LinkedHashMap<>();
        var ticket = result.path("ticket");
        body.put("generation", generation(context)); body.put("memberId", member); body.put("popupId", popup);
        body.put("ticketId", ticket.path("id").asString()); body.put("entryId", ticket.path("entryId").asString());
        body.put("claimId", ticket.path("claimId").asString()); body.put("requestKey", requestKey);
        Instant firstReceivedAt = ticket.has("claimSec") ? instant(ticket, "claimSec", "claimNano") : receivedAt;
        body.put("receivedAt", firstReceivedAt.toString());
        String claimId = core.post("claims", body).path("claimId").asString();
        return new ReservationClaim(claimId, ticket.path("id").asString(), ticket.path("entryId").asString(), firstReceivedAt);
    }

    private JsonNode context(String operation, long member, long popup, Instant now) {
        return measuredContext(operation, () -> core.context(member, popup), now);
    }

    private JsonNode context(String operation, long popup, Instant now) {
        return measuredContext(operation, () -> core.context(popup), now);
    }

    private JsonNode measuredContext(String operation, java.util.function.Supplier<JsonNode> request, Instant now) {
        try {
            return validateContext(meters.timer("popeye.queue.context", "operation", operation).record(request), now);
        } catch (QueueFailure failure) {
            if (failure.status == 503) {
                var cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failure);
                String reason = cause == failure ? "unconfigured" : cause.getClass().getSimpleName();
                meters.counter("popeye.queue.unavailable", "reason", reason).increment();
            }
            throw failure;
        }
    }

    private JsonNode validateContext(JsonNode context, Instant now) {
        var source = context.path("popup");
        if (source.isNull() || source.isMissingNode() || !source.path("visible").asBoolean()
                || !now.isBefore(Instant.parse(source.path("endsAt").asString()))) throw new QueueFailure(404, "POPUP_NOT_FOUND");
        return context;
    }

    private JsonNode execute(JsonNode context, String action, long member, long popup, Instant now, Map<String, Object> extra) {
        if (!context.path("control").path("running").asBoolean()) {
            meters.counter("popeye.queue.unavailable", "reason", "paused").increment();
            throw QueueFailure.busy();
        }
        return store.execute(generation(context), action, member, popup, now, extra);
    }

    private static String generation(JsonNode context) { return context.path("control").path("generation").asString(); }
    private static String reservation(JsonNode context) {
        var value = context.path("reservation").path("reservationId");
        return value.isString() ? value.asString() : null;
    }
    private Reply confirmedState(long popup, String reservation, Instant now) {
        return new Reply("RESERVATION_CONFIRMED", new State(Long.toString(popup), null, null, reservation, formatTime(now)));
    }
    private Reply state(JsonNode result, long popup, Instant now) {
        var t = result.path("ticket");
        Ticket ticket = t.isObject() ? new Ticket(t.path("id").asString(), t.path("number").asLong(),
                stamp(t, "issueSec", "issueNano"), stamp(t, "callSec", "callNano"),
                t.has("callSec") ? formatTime(instant(t, "callSec", "callNano").plus(settings.callGrace())) : null) : null;
        Entry entry = t.has("entryId") ? entry(t, popup, now) : null;
        return new Reply(result.path("code").asString(), new State(Long.toString(popup), ticket, entry, null, formatTime(now)));
    }
    private Entry entry(JsonNode ticket, long popup, Instant now) {
        Instant expires = ticket.has("expireSec") ? instant(ticket, "expireSec", "startNano") : null;
        Long remaining = null;
        if (expires != null) {
            Duration duration = Duration.between(now, expires);
            remaining = Math.max(0L, duration.getSeconds() + (duration.getNano() == 0 ? 0 : 1));
        }
        return new Entry(Long.toString(popup), ticket.path("entryId").asString(), ticket.path("id").asString(),
                ticket.path("token").asString(), stamp(ticket, "enterSec", "enterNano"),
                stamp(ticket, "autoSec", "enterNano"), stamp(ticket, "startSec", "startNano"),
                stamp(ticket, "expireSec", "startNano"), remaining, formatTime(now));
    }
    private static String stamp(JsonNode node, String seconds, String nanos) {
        return node.has(seconds) ? formatTime(instant(node, seconds, nanos)) : null;
    }
    private static String formatTime(Instant value) {
        return TIME.format(value.truncatedTo(ChronoUnit.SECONDS));
    }
    private static Instant instant(JsonNode node, String seconds, String nanos) {
        return Instant.ofEpochSecond(node.path(seconds).asLong(), node.path(nanos).asInt());
    }
}
