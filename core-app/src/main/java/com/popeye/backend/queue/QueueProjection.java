package com.popeye.backend.queue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Only the operator may publish a fresh generation. Never invoked on startup or reconnect. */
@Service
@ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "true")
public class QueueProjection {
    static final String PREFIX = "{popeye-queue}:";
    static final String MARKER = PREFIX + "generation";
    private static final DefaultRedisScript<Long> CONTROL = new DefaultRedisScript<>("""
            local generation, action = ARGV[1], ARGV[2]
            local root = '{popeye-queue}:' .. generation .. ':'
            local current = redis.call('GET', KEYS[1])
            if action == 'pause' then
                if current and current ~= generation then return 0 end
                redis.call('DEL', KEYS[1], root .. 'stage', root .. 'lease')
                return 1
            end
            local run = string.match(redis.call('INFO','server'), 'run_id:(%w+)')
            if not run then return 0 end
            if action == 'stage' then
                if current then return 0 end
                redis.call('SET', root .. 'stage', run)
            elseif action == 'activate' then
                if current or redis.call('GET', root .. 'stage') ~= run then return 0 end
                redis.call('DEL', root .. 'stage')
                redis.call('SET', root .. 'lease', run, 'PX', ARGV[3])
                redis.call('SET', KEYS[1], generation)
            elseif action == 'renew' then
                if current ~= generation or redis.call('GET', root .. 'lease') ~= run then return 0 end
                redis.call('PEXPIRE', root .. 'lease', ARGV[3])
            else return 0 end
            return 1
            """, Long.class);

    private final QueueControlRepository control;
    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transaction;
    private final long leaseMillis;

    QueueProjection(QueueControlRepository control, JdbcClient jdbc, StringRedisTemplate redis,
                    PlatformTransactionManager manager, @Value("${popeye.queue.lease-ms:10000}") long leaseMillis) {
        this.control = control;
        this.jdbc = jdbc;
        this.redis = redis;
        this.transaction = new TransactionTemplate(manager);
        if (leaseMillis < 1) throw new IllegalArgumentException("Positive queue lease required");
        this.leaseMillis = leaseMillis;
    }

    void command(String generation, String action) {
        try {
            if (!Long.valueOf(1).equals(redis.execute(CONTROL, List.of(MARKER), generation, action,
                    Long.toString(leaseMillis)))) throw busy();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            throw busy();
        }
    }

    public void pause(String generation) {
        transaction.executeWithoutResult(status -> {
            if (!control.control(true).generation().equals(generation)) throw busy();
            command(generation, "pause");
            control.pause(generation);
        });
    }

    public QueueControlRepository.Control recover() {
        pause(control.control().generation());
        while (control.expireClaims() == QueueControlRepository.EXPIRY_BATCH_SIZE) {
            // Drain expired claims in separate transactions.
        }
        var next = control.prepareRecovery();
        transaction.executeWithoutResult(status -> {
            requireInactive(next.generation());
            snapshot(next.generation());
            command(next.generation(), "stage");
        });
        return next;
    }

    public void activate(String generation) {
        transaction.executeWithoutResult(status -> {
            requireInactive(generation);
            // Lock the actual pending rows, not a high-water ID: transactions may commit out of order.
            var pending = jdbc.sql("SELECT id FROM queue_outbox WHERE delivered_at IS NULL FOR UPDATE")
                    .query(Long.class).list();
            snapshot(generation);
            for (long id : pending) delivered(id);
            control.activate(generation);
        });
        // Publish after MySQL commits. Concurrent pause removes the stage token and wins.
        try {
            command(generation, "activate");
        } catch (RuntimeException failure) {
            control.pause(generation);
            throw failure;
        }
    }

    private void requireInactive(String generation) {
        var current = control.control(true);
        if (current.running() || !generation.equals(current.generation())) throw busy();
    }

    void delivered(List<Long> ids) {
        if (ids.isEmpty()) return;
        jdbc.sql("UPDATE queue_outbox SET delivered_at=CURRENT_TIMESTAMP(6) WHERE id IN (:ids)").param("ids", ids).update();
    }

    void delivered(long id) {
        jdbc.sql("UPDATE queue_outbox SET delivered_at=CURRENT_TIMESTAMP(6) WHERE id=?").param(id).update();
    }

    private void snapshot(String generation) {
        for (long popup : jdbc.sql("SELECT id FROM popups ORDER BY id").query(Long.class).list()) {
            loadPopup(generation, popup);
        }
    }

    void loadPopup(String generation, long popup) {
        String root = PREFIX + generation + ":";
        var policy = control.context(null, popup).popup();
        if (policy == null) throw busy();
        String index = root + "reserved:" + popup;
        Map<String, String> reservations = new HashMap<>();
        jdbc.sql("SELECT user_id, id FROM reservations WHERE popup_id=?").param(popup)
                .query((row, i) -> Map.entry(row.getString(1), row.getString(2)))
                .list().forEach(row -> reservations.put(row.getKey(), row.getValue()));
        reservations.put("_ready", generation);
        redis.opsForHash().putAll(index, reservations);
        if (!reservations.equals(redis.opsForHash().entries(index))) throw busy();
        redis.opsForHash().putAll(root + "meta:" + popup, Map.of(
                "ready", generation, "visible", policy.visible() ? "1" : "0",
                "openSec", Long.toString(policy.opensAt().getEpochSecond()),
                "openNano", Integer.toString(policy.opensAt().getNano()),
                "endSec", Long.toString(policy.endsAt().getEpochSecond()),
                "endNano", Integer.toString(policy.endsAt().getNano())));
        redis.opsForSet().add(root + "catalog", Long.toString(popup));
    }

    static ResponseStatusException busy() { return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE); }
}
