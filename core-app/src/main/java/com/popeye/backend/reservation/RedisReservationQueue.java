package com.popeye.backend.reservation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.queue.QueueControlRepository;
import com.popeye.backend.reservation.QueueReservationClient.Claim;
import com.popeye.backend.reservation.QueueReservationClient.Failure;
import com.popeye.backend.reservation.ReservationService.Command;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "true")
public class RedisReservationQueue implements ReservationQueue {
    private static final JsonMapper JSON = new JsonMapper();
    private final StringRedisTemplate redis;
    private final QueueControlRepository control;
    private final Clock clock;
    private final DefaultRedisScript<String> script;
    private final long duration;

    RedisReservationQueue(StringRedisTemplate redis, QueueControlRepository control,
                          @Qualifier("applicationClock") Clock clock,
                          @Value("${popeye.queue.booking-duration:300s}") java.time.Duration duration) throws IOException {
        this.redis = redis;
        this.control = control;
        this.clock = clock;
        this.duration = duration.toSeconds();
        script = new DefaultRedisScript<>(new ClassPathResource("queue.lua")
                .getContentAsString(StandardCharsets.UTF_8), String.class);
    }

    private JsonNode execute(String action, String generation, long member, long popup, Instant now, Map<String, String> extra) {
        var args = new HashMap<String, Object>(extra);
        args.put("version", 2);
        args.put("generation", generation);
        args.put("action", action);
        args.put("member", Long.toString(member));
        args.put("popup", Long.toString(popup));
        args.put("nowSec", now.getEpochSecond());
        args.put("nowNano", now.getNano());
        args.put("duration", duration);
        final JsonNode result;
        try {
            result = JSON.readTree(redis.execute(script, List.of("{popeye-queue}:generation"), JSON.writeValueAsString(args)));
        } catch (RuntimeException unavailable) {
            throw Failure.busy();
        }
        if (result.path("status").asInt() != 200) throw QueueReservationClient.rejection(result.path("code").asString());
        return result;
    }

    @Override public Result verify(long member, long popup, String token, Instant now) {
        try {
            var t = execute("verify", "", member, popup, now, Map.of("token", token)).path("ticket");
            return new Granted(UUID.fromString(t.path("id").asString()), t.has("expireSec")
                    ? Optional.of(Instant.ofEpochSecond(t.path("expireSec").asLong(), t.path("startNano").asInt()))
                    : Optional.empty());
        } catch (Failure failure) {
            return failure.verificationRejection();
        }
    }

    @Override public Claim begin(Command command, String token) {
        var result = execute("begin", "", command.memberId(), command.popupId(), command.receivedAt(),
                Map.of("token", token, "requestKey", command.key().toString(), "claimId", UUID.randomUUID().toString()));
        var t = result.path("ticket");
        var claim = new Claim(UUID.fromString(t.path("claimId").asString()), UUID.fromString(t.path("id").asString()),
                UUID.fromString(t.path("entryId").asString()),
                Instant.ofEpochSecond(t.path("claimSec").asLong(), t.path("claimNano").asInt()),
                result.path("generation").asString());
        try {
            control.recordClaim(new QueueControlRepository.Claim(claim.generation(), command.memberId(), command.popupId(),
                    claim.ticketId().toString(), claim.entryId().toString(), command.key().toString(),
                    claim.claimId().toString(), claim.receivedAt()));
        } catch (RuntimeException uncertain) {
            // Leave Redis pending until the durable outcome is known.
            throw Failure.busy();
        }
        return claim;
    }

    public JsonNode pending(String generation) {
        return execute("active", generation, 0, 0, clock.instant(), Map.of()).path("entries");
    }

    public void replay(String generation, long member, long popup, QueueControlRepository.Reservation saved) {
        execute("complete", generation, member, popup, clock.instant(),
                Map.of("ticketId", saved.ticketId(), "entryId", "", "reservationId", saved.reservationId()));
    }

    public void release(QueueControlRepository.Claim claim) {
        execute("failClaim", claim.generation(), claim.memberId(), claim.popupId(), clock.instant(),
                Map.of("ticketId", claim.ticketId(), "entryId", claim.entryId(), "claimId", claim.claimId()));
    }

    @Override public void committed(Command command, Claim claim, long reservationId) {
        execute("complete", claim.generation(), command.memberId(), command.popupId(), clock.instant(),
                Map.of("ticketId", claim.ticketId().toString(), "entryId", claim.entryId().toString(),
                        "reservationId", Long.toString(reservationId)));
    }

    @Override public void failed(Command command, Claim claim) {
        execute("failClaim", claim.generation(), command.memberId(), command.popupId(), clock.instant(),
                Map.of("ticketId", claim.ticketId().toString(), "entryId", claim.entryId().toString(),
                        "claimId", claim.claimId().toString()));
    }
}
