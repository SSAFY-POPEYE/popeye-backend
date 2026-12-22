package com.popeye.queue;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class QueueStore {
    static final String GENERATION = "{popeye-queue}:generation";
    private static final JsonMapper JSON = new JsonMapper();
    private final StringRedisTemplate redis;
    @Autowired private MeterRegistry meters = new SimpleMeterRegistry();
    private final CoreQueueClient core;
    private final QueueSettings settings;
    private final DefaultRedisScript<String> script;

    public QueueStore(StringRedisTemplate redis, CoreQueueClient core, QueueSettings settings) {
        this.redis = redis; this.core = core; this.settings = settings;
        try (var input = new ClassPathResource("queue.lua").getInputStream()) {
            script = new DefaultRedisScript<>(new String(input.readAllBytes(), StandardCharsets.UTF_8), String.class);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to read queue.lua at startup", exception);
        }
    }

    JsonNode independent(String action, long member, long popup, Instant now, Map<String, Object> extra) {
        return execute("", action, member, popup, now, extra);
    }

    JsonNode execute(String generation, String action, long member, long popup, Instant now, Map<String, Object> extra) {
        Map<String, Object> args = new LinkedHashMap<>(extra);
        if (generation.isEmpty()) args.put("version", 2);
        args.put("generation", generation); args.put("action", action); args.put("member", Long.toString(member));
        args.put("popup", Long.toString(popup)); args.put("nowSec", now.getEpochSecond()); args.put("nowNano", now.getNano());
        args.put("grace", settings.callGrace().toSeconds()); args.put("autoDelay", settings.autoStartDelay().toSeconds());
        args.put("duration", settings.bookingDuration().toSeconds()); args.put("retention", settings.historyRetentionAfterClose().toSeconds());
        args.put("globalCapacity", settings.globalCapacity()); args.put("popupCapacity", settings.popupCapacity());
        args.put("batch", settings.callBatchSize());
        if (generation.isEmpty() && action.equals("worker")) {
            var interval = settings.worker().interval();
            args.put("intervalMs", interval == null ? 1000 : Math.max(1, interval.toMillis()));
        }
        final JsonNode result;
        try {
            String output = meters.timer("popeye.queue.redis", "operation", action)
                    .record(() -> redis.execute(script, List.of(GENERATION), JSON.writeValueAsString(args)));
            if (output == null) throw QueueFailure.busy();
            result = JSON.readTree(output);
        } catch (Exception error) {
            meters.counter("popeye.queue.unavailable", "reason", "redis").increment();
            if (!generation.isEmpty()) core.pause(generation);
            throw QueueFailure.busy(error);
        }
        int status = result.path("status").asInt();
        if (status >= 400) {
            if (status == 503) meters.counter("popeye.queue.unavailable", "reason", "fenced").increment();
            if (!generation.isEmpty() && result.path("fenced").asBoolean()) core.pause(generation);
            throw new QueueFailure(status, result.path("code").asString());
        }
        return result;
    }

    /**
     * Called only by explicit manual resume, after core has paused and checked pending claims.
     * The shared Lettuce connection may still be waiting on its reconnect backoff after a Redis outage,
     * so it is replaced before writing the new generation. Requests cut off by the reset belong to the
     * old, already paused generation and fail closed.
     */
    void initialize(String generation) {
        try {
            if (redis.getConnectionFactory() instanceof LettuceConnectionFactory lettuce) lettuce.resetConnection();
            redis.opsForValue().set(GENERATION, generation);
        }
        catch (Exception error) { throw QueueFailure.busy(error); }
    }
}
