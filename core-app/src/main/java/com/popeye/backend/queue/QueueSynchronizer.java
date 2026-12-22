package com.popeye.backend.queue;

import java.time.Instant;

import com.popeye.backend.reservation.RedisReservationQueue;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Deliver at least once. Re-read the current MySQL row instead of replaying stale payloads. */
@Component
@ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "true")
public class QueueSynchronizer {
    private static final int BATCH = 100;
    private final QueueControlRepository control;
    private final QueueProjection projection;
    private final RedisReservationQueue queue;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private volatile double oldestSeconds;

    QueueSynchronizer(QueueControlRepository control, QueueProjection projection, RedisReservationQueue queue,
                      JdbcClient jdbc, PlatformTransactionManager manager, MeterRegistry metrics) {
        this.control = control;
        this.projection = projection;
        this.queue = queue;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        metrics.gauge("popeye.queue.outbox.oldest.seconds", this, sync -> sync.oldestSeconds);
    }

    public void runOnce() {
        var current = control.control();
        if (!current.running()) return;
        var generation = current.generation();
        control.expireClaims();
        for (var entry : queue.pending(generation)) {
            var claim = new QueueControlRepository.Claim(generation, entry.path("memberId").asLong(),
                    entry.path("popupId").asLong(), entry.path("ticketId").asString(), entry.path("entryId").asString(),
                    entry.path("requestKey").asString(), entry.path("claimId").asString(),
                    Instant.ofEpochSecond(entry.path("claimSec").asLong(), entry.path("claimNano").asInt()));
            var saved = control.reservation(claim.memberId(), claim.popupId());
            if (saved != null && saved.ticketId().equals(claim.ticketId())) {
                control.committed(claim.memberId(), claim.popupId(), claim.ticketId(), claim.entryId(), saved.reservationId());
                queue.replay(generation, claim.memberId(), claim.popupId(), saved);
            } else if (control.failedClaim(claim.claimId(), claim.memberId(), claim.popupId(), claim.ticketId(),
                    claim.entryId()) || control.retireUnregisteredClaim(claim)) {
                queue.release(claim);
            }
        }
        oldestSeconds = jdbc.sql("""
                SELECT COALESCE(TIMESTAMPDIFF(MICROSECOND, MIN(created_at), CURRENT_TIMESTAMP(6)), 0) / 1000000
                FROM queue_outbox WHERE delivered_at IS NULL
                """).query(Double.class).single();
        // Never renew an expired lease or hide a backlog behind a successful heartbeat.
        if (Boolean.TRUE.equals(tx.execute(status -> deliver(generation)))) {
            projection.command(generation, "renew");
        }
    }

    private record Event(long id, long popup, Long member) {}

    private boolean deliver(String generation) {
        var events = jdbc.sql("""
                SELECT id, popup_id, member_id FROM queue_outbox
                WHERE delivered_at IS NULL ORDER BY id LIMIT ? FOR UPDATE
                """).param(BATCH).query((row, i) -> new Event(row.getLong(1), row.getLong(2),
                        row.getObject(3, Long.class))).list();
        for (var event : events) {
            if (event.member() == null) {
                projection.loadPopup(generation, event.popup());
            } else {
                var saved = control.reservation(event.member(), event.popup());
                if (saved == null) throw QueueProjection.busy();
                queue.replay(generation, event.member(), event.popup(), saved);
            }
            projection.delivered(event.id());
        }
        return events.size() < BATCH;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "true")
    @ConditionalOnProperty(name = "popeye.queue.sync-enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {
        private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(Schedule.class);
        private final QueueSynchronizer sync;
        Schedule(QueueSynchronizer sync) { this.sync = sync; }

        // Lease renewal must not wait for a report worker blocked on an external AI call.
        @Bean
        static ThreadPoolTaskScheduler queueSyncScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("queue-sync-");
            return scheduler;
        }

        @Scheduled(fixedDelayString = "${popeye.queue.sync-ms:500}", scheduler = "queueSyncScheduler")
        void synchronize() {
            try {
                sync.runOnce();
            } catch (RuntimeException failure) {
                LOG.warn("Queue synchronization failed. Admission lease was not renewed.");
            }
        }
    }
}
