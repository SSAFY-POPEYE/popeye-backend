package com.popeye.queue;

import java.time.Instant;

import com.popeye.auth.InternalServiceSecurity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.*;

@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "popeye.queue.independent", havingValue = "false", matchIfMissing = true)
@RequestMapping("/internal/queue")
public class QueueInternalController {
    private final QueueService service;
    private final QueueRecoveryControl recovery;
    private final QueueReservationLifecycle reservations;
    public QueueInternalController(QueueService service, QueueRecoveryControl recovery, QueueReservationLifecycle reservations) {
        this.service = service;
        this.recovery = recovery;
        this.reservations = reservations;
    }
    public record Verify(long memberId, long popupId, String entryToken) {}
    public record Begin(long memberId, long popupId, String entryToken, String requestKey, Instant receivedAt) {}
    public record Completion(long memberId, long popupId, String ticketId, String entryId, String reservationId) {}
    public record Failed(long memberId, long popupId, String ticketId, String entryId, String claimId) {}

    @PostMapping("/reservations/verify") QueueService.EntryAccess verify(@RequestBody Verify body) {
        return service.verify(body.memberId(), body.popupId(), body.entryToken());
    }

    @PostMapping("/resume") void resume() { recovery.resumeAfterReconciliation(); }
    @PostMapping("/reservations/begin") QueueService.ReservationClaim begin(@RequestBody Begin body) {
        return reservations.claimReservation(body.memberId(), body.popupId(), body.entryToken(), body.requestKey(), body.receivedAt());
    }

    @PostMapping("/reservations/failed") void failed(@RequestBody Failed body) {
        reservations.reservationFailed(body.memberId(), body.popupId(), body.ticketId(), body.entryId(), body.claimId());
    }

    @PostMapping("/reservations/committed") void committed(@RequestBody Completion body) {
        reservations.reservationCommitted(body.memberId(), body.popupId(), body.ticketId(), body.entryId(), body.reservationId());
    }
    @ExceptionHandler(QueueFailure.class)
    org.springframework.http.ResponseEntity<?> failed(QueueFailure error) {
        return org.springframework.http.ResponseEntity.status(error.status)
                .body(new QueueController.Error(error.code, "내부 처리를 완료할 수 없어요.", java.util.List.of()));
    }
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication
    static class Security {
        @Bean @Order(1)
        SecurityFilterChain queueInternalSecurity(HttpSecurity http,
                @Value("${popeye.queue.internal-secret:}") String secret) throws Exception {
            return InternalServiceSecurity.build(http, "/internal/queue/**", secret);
        }
    }
}
