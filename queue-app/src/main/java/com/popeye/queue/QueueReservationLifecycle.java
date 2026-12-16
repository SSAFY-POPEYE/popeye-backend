package com.popeye.queue;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class QueueReservationLifecycle {
    private final QueueService service;
    private final CoreQueueClient core;
    private final QueueStore store;
    private final Clock clock;
    public QueueReservationLifecycle(QueueService service, CoreQueueClient core, QueueStore store, @Qualifier("applicationClock") Clock clock) {
        this.service = service; this.core = core; this.store = store; this.clock = clock;
    }
    public String beginReservation(long member, long popup, String entryToken, String requestKey, Instant receivedAt) {
        return claimReservation(member, popup, entryToken, requestKey, receivedAt).claimId();
    }

    QueueService.ReservationClaim claimReservation(long member, long popup, String entryToken, String requestKey, Instant receivedAt) {
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 128) throw QueueFailure.busy();
        if (receivedAt == null || receivedAt.isAfter(clock.instant())) throw QueueFailure.busy();
        return service.begin(member, popup, entryToken, requestKey, receivedAt);
    }
    public void reservationCommitted(long member, long popup, String ticketId, String entryId, String reservationId) {
        Map<String, Object> body = Map.of("memberId", member, "popupId", popup, "ticketId", ticketId, "entryId", entryId,
                "reservationId", reservationId);
        if (!core.post("committed", body).asBoolean()) return;
        var control = core.control();
        if (control.path("running").asBoolean()) store.execute(control.path("generation").asString(), "complete",
                member, popup, clock.instant(), body);
    }

    void reservationFailed(long member, long popup, String ticketId, String entryId, String claimId) {
        var control = core.control();
        if (control.path("running").asBoolean()) {
            store.execute(control.path("generation").asString(), "failClaim", member, popup, clock.instant(),
                    Map.of("ticketId", ticketId, "entryId", entryId, "claimId", claimId));
        }
    }
}
