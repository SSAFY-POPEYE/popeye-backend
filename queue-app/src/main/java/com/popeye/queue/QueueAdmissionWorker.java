package com.popeye.queue;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class QueueAdmissionWorker {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(QueueAdmissionWorker.class);
    private final CoreQueueClient core;
    private final QueueStore store;
    private final Clock clock;
    private final QueueSettings settings;
    @org.springframework.beans.factory.annotation.Value("${popeye.queue.independent:false}")
    private boolean independent;
    private ScheduledExecutorService executor;

    public QueueAdmissionWorker(CoreQueueClient core, QueueStore store, @Qualifier("applicationClock") Clock clock, QueueSettings settings) {
        this.core = core; this.store = store; this.clock = clock; this.settings = settings;
    }
    public void runOnce() {
        if (independent) {
            store.independent("worker", 0, 0, clock.instant(), Map.of());
            return;
        }
        var control = core.control();
        if (!control.path("running").asBoolean()) throw QueueFailure.busy();
        String generation = control.path("generation").asString();
        var entries = store.execute(generation, "active", 0, 0, clock.instant(), Map.of()).path("entries");
        // Send even an empty candidate list so MySQL-only claims can expire.
        for (var resolution : core.post("reconcile", entries.isArray() ? entries : List.of())) {
            long memberId = resolution.path("memberId").asLong();
            long popupId = resolution.path("popupId").asLong();
            String ticketId = resolution.path("ticketId").asString();
            String entryId = resolution.path("entryId").asString();
            if (resolution.path("reservationId").isString()) {
                store.execute(generation, "complete", memberId, popupId, clock.instant(),
                        Map.of("ticketId", ticketId, "entryId", entryId,
                                "reservationId", resolution.path("reservationId").asString()));
            } else if (resolution.path("failedClaimId").isString()) {
                store.execute(generation, "failClaim", memberId, popupId, clock.instant(),
                        Map.of("ticketId", ticketId, "entryId", entryId, "claimId", resolution.path("failedClaimId").asString()));
            }
        }
        store.execute(generation, "worker", 0, 0, clock.instant(), Map.of());
    }
    @PostConstruct void schedule() {
        if (!settings.worker().enabled()) return;
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            var thread = new Thread(runnable, "queue-admission"); thread.setDaemon(true); return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try { runOnce(); } catch (Exception error) { LOG.warn("Queue admission is unavailable; no new calls were issued by this run"); }
        }, 0, settings.worker().interval().toMillis(), TimeUnit.MILLISECONDS);
    }
    @PreDestroy void stop() { if (executor != null) executor.shutdownNow(); }
}
