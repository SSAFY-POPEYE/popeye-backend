package com.popeye.backend.queue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;

import javax.sql.DataSource;

import com.popeye.backend.queue.QueueControlRepository.Claim;
import com.popeye.backend.queue.QueueControlRepository.MemberPopup;
import com.popeye.backend.reservation.RedisReservationQueue;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Deliver at least once. Re-read the current MySQL row instead of replaying stale payloads. */
@Component
@ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "true")
public class QueueSynchronizer {
    private static final int BATCH = 100;
    // The reservation request itself normally settles its claim. Reconcile only the ones it left behind.
    private static final Duration SETTLEMENT_GRACE = Duration.ofSeconds(2);
    private final QueueControlRepository control;
    private final QueueProjection projection;
    private final RedisReservationQueue queue;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private volatile double oldestSeconds;

    /**
     * Every statement must use the dedicated pool. The collaborators are therefore created here instead of
     * injected: the shared beans, and their @Transactional proxies, are bound to the main pool.
     */
    QueueSynchronizer(@Qualifier(QueueSyncPoolConfiguration.NAME) DataSource dataSource, RedisReservationQueue queue,
                      StringRedisTemplate redis, @Qualifier("applicationClock") Clock clock, MeterRegistry metrics,
                      @Value("${popeye.queue.claim-processing-seconds:30}") long claimProcessingSeconds,
                      @Value("${popeye.queue.lease-ms:10000}") long leaseMillis) {
        var manager = new JdbcTransactionManager(dataSource);
        this.jdbc = JdbcClient.create(dataSource);
        this.control = new QueueControlRepository(jdbc, clock, claimProcessingSeconds);
        this.projection = new QueueProjection(control, jdbc, redis, manager, leaseMillis);
        this.queue = queue;
        this.clock = clock;
        this.tx = new TransactionTemplate(manager);
        // Repeatable read would lock the gap after the last undelivered event and block new reservations.
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        metrics.gauge("popeye.queue.outbox.oldest.seconds", this, sync -> sync.oldestSeconds);
    }

    public void runOnce() {
        var current = control.control();
        if (!current.running()) return;
        var generation = current.generation();
        tx.executeWithoutResult(status -> control.expireClaims());
        reconcile(generation);
        oldestSeconds = jdbc.sql("""
                SELECT COALESCE(TIMESTAMPDIFF(MICROSECOND, MIN(created_at), CURRENT_TIMESTAMP(6)), 0) / 1000000
                FROM queue_outbox WHERE delivered_at IS NULL
                """).query(Double.class).single();
        // Never renew an expired lease or hide a backlog behind a successful heartbeat.
        // Each batch commits on its own. If draining outlasts the lease, Redis rejects the next replay.
        while (!Boolean.TRUE.equals(tx.execute(status -> deliver(generation)))) {
            // A full batch means that more events may be waiting.
        }
        projection.command(generation, "renew");
    }

    private void reconcile(String generation) {
        var settledBefore = clock.instant().minus(SETTLEMENT_GRACE);
        var claims = new ArrayList<Claim>();
        for (var entry : queue.pending(generation)) {
            var claim = new Claim(generation, entry.path("memberId").asLong(),
                    entry.path("popupId").asLong(), entry.path("ticketId").asString(), entry.path("entryId").asString(),
                    entry.path("requestKey").asString(), entry.path("claimId").asString(),
                    Instant.ofEpochSecond(entry.path("claimSec").asLong(), entry.path("claimNano").asInt()));
            if (!claim.receivedAt().isAfter(settledBefore)) claims.add(claim);
        }
        // Read statuses first: a claim seen as failed can no longer produce a reservation.
        var statuses = control.claimStatuses(claims.stream().map(Claim::claimId).toList());
        var reservations = control.reservations(claims.stream().map(QueueSynchronizer::key).toList());
        for (var claim : claims) {
            var saved = reservations.get(key(claim));
            var status = statuses.get(claim.claimId());
            if (saved != null && saved.ticketId().equals(claim.ticketId())) {
                if (!"COMMITTED".equals(status)) {
                    control.committed(claim.memberId(), claim.popupId(), claim.ticketId(), claim.entryId(), saved.reservationId());
                }
                queue.replay(generation, claim.memberId(), claim.popupId(), saved);
            } else if ("FAILED".equals(status) || status == null && control.expired(claim.receivedAt())
                    && Boolean.TRUE.equals(tx.execute(ignored -> control.retireUnregisteredClaim(claim)))) {
                queue.release(claim);
            }
        }
    }

    private static MemberPopup key(Claim claim) { return new MemberPopup(claim.memberId(), claim.popupId()); }

    private record Event(long id, long popup, Long member) {}

    private boolean deliver(String generation) {
        var events = jdbc.sql("""
                SELECT id, popup_id, member_id FROM queue_outbox
                WHERE delivered_at IS NULL ORDER BY id LIMIT ? FOR UPDATE
                """).param(BATCH).query((row, i) -> new Event(row.getLong(1), row.getLong(2),
                        row.getObject(3, Long.class))).list();
        var reservations = control.reservations(events.stream().filter(event -> event.member() != null)
                .map(event -> new MemberPopup(event.member(), event.popup())).toList());
        for (var event : events) {
            if (event.member() == null) {
                projection.loadPopup(generation, event.popup());
            } else {
                var saved = reservations.get(new MemberPopup(event.member(), event.popup()));
                if (saved == null) throw QueueProjection.busy();
                queue.replay(generation, event.member(), event.popup(), saved);
            }
        }
        projection.delivered(events.stream().map(Event::id).toList());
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
