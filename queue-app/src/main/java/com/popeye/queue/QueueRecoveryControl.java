package com.popeye.queue;

import java.util.Map;

import org.springframework.stereotype.Component;

/** Explicit service/operator operation, never called by reconnect or application startup. */
@Component
public class QueueRecoveryControl {
    private final CoreQueueClient core;
    private final QueueStore store;
    public QueueRecoveryControl(CoreQueueClient core, QueueStore store) { this.core = core; this.store = store; }
    public void resumeAfterReconciliation() {
        String generation = core.post("recover", Map.of()).path("generation").asString();
        store.initialize(generation);
        core.post("activate", Map.of("generation", generation));
    }
}
