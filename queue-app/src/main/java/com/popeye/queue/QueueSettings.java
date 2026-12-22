package com.popeye.queue;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("popeye.queue")
public record QueueSettings(String coreBaseUrl, String internalSecret, int globalCapacity, int popupCapacity,
                            int callBatchSize, Duration callGrace, Duration autoStartDelay, Duration bookingDuration,
                            Duration historyRetentionAfterClose, Worker worker, boolean independent) {
    public record Worker(boolean enabled, Duration interval) {}
    public QueueSettings {
        callGrace = callGrace == null ? Duration.ofSeconds(180) : callGrace;
        autoStartDelay = autoStartDelay == null ? Duration.ofSeconds(60) : autoStartDelay;
        bookingDuration = bookingDuration == null ? Duration.ofSeconds(300) : bookingDuration;
        historyRetentionAfterClose = historyRetentionAfterClose == null ? Duration.ofHours(24) : historyRetentionAfterClose;
        worker = worker == null ? new Worker(false, null) : worker;
        for (var time : new Duration[]{callGrace, autoStartDelay, bookingDuration, historyRetentionAfterClose}) {
            if (time.isNegative() || time.isZero() || time.getNano() != 0) throw new IllegalArgumentException("Queue durations require positive whole seconds");
        }
        if (globalCapacity < 0 || popupCapacity < 0 || callBatchSize < 0) throw new IllegalArgumentException("Queue capacities cannot be negative");
        if (worker.enabled() && (globalCapacity < 1 || popupCapacity < 1 || callBatchSize < 1
                || worker.interval() == null || worker.interval().toMillis() < 1 || worker.interval().isNegative()
                || (!independent && (coreBaseUrl == null || coreBaseUrl.isBlank() || internalSecret == null || internalSecret.isBlank())))) {
            throw new IllegalArgumentException("Enabled queue worker requires explicit capacity, interval and core service configuration");
        }
    }
}
