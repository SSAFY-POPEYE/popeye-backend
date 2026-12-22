package com.popeye.backend.queue;

import java.time.Instant;

import com.popeye.auth.InternalServiceSecurity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.*;

/** Service-only, outside the browser API namespace and Swagger groups. */
@RestController
@RequestMapping("/internal/queue")
public class QueueInternalController {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private QueueProjection projection;
    private final QueueControlRepository control;
    public QueueInternalController(QueueControlRepository control) { this.control = control; }
    public record Generation(String generation) {}
    public record Completion(long memberId, long popupId, String ticketId, String entryId, String reservationId) {}
    public record Candidate(long memberId, long popupId, String ticketId, String entryId, String claimId,
                            String generation, String requestKey, Long claimSec, Integer claimNano) {
        QueueControlRepository.Claim pendingClaim() {
            if (claimId == null || generation == null || requestKey == null || claimSec == null || claimNano == null) return null;
            return new QueueControlRepository.Claim(generation, memberId, popupId, ticketId, entryId,
                    requestKey, claimId, Instant.ofEpochSecond(claimSec, claimNano));
        }
    }
    public record Reconciled(long memberId, long popupId, String ticketId, String entryId,
                             String reservationId, String failedClaimId) {}

    @GetMapping("/control") QueueControlRepository.Control control() { return control.control(); }
    @GetMapping("/context") QueueControlRepository.Context context(@RequestParam(required = false) Long memberId, @RequestParam long popupId) {
        return control.context(memberId, popupId);
    }
    @PostMapping("/pause") void pause(@RequestBody Generation body) {
        if (projection != null) projection.pause(body.generation());
        else control.pause(body.generation());
    }
    @PostMapping("/recover") QueueControlRepository.Control recover() {
        if (projection != null) return projection.recover();
        control.pause(control.control().generation());
        while (control.expireClaims() == QueueControlRepository.EXPIRY_BATCH_SIZE) {
            // Each batch commits before taking more row locks.
        }
        return control.prepareRecovery();
    }
    @PostMapping("/activate") void activate(@RequestBody Generation body) {
        if (projection != null) projection.activate(body.generation());
        else control.activate(body.generation());
    }
    @PostMapping("/resume") void resume() {
        if (projection == null) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND);
        var next = projection.recover();
        projection.activate(next.generation());
    }

    @PostMapping("/claims") java.util.Map<String, String> claim(@RequestBody QueueControlRepository.Claim body) {
        return java.util.Map.of("claimId", control.recordClaim(body));
    }
    @PostMapping("/committed") boolean committed(@RequestBody Completion body) {
        return control.committed(body.memberId(), body.popupId(), body.ticketId(), body.entryId(), body.reservationId());
    }
    @PostMapping("/reconcile") java.util.List<Reconciled> reconcile(@RequestBody java.util.List<Candidate> candidates) {
        control.expireClaims();
        var result = new java.util.ArrayList<Reconciled>();
        for (var candidate : candidates) {
            var saved = control.reservation(candidate.memberId(), candidate.popupId());
            if (saved != null && saved.ticketId().equals(candidate.ticketId())) {
                control.committed(candidate.memberId(), candidate.popupId(), candidate.ticketId(), candidate.entryId(), saved.reservationId());
                result.add(new Reconciled(candidate.memberId(), candidate.popupId(), candidate.ticketId(),
                        candidate.entryId(), saved.reservationId(), null));
            } else if (failed(candidate)) {
                result.add(new Reconciled(candidate.memberId(), candidate.popupId(), candidate.ticketId(),
                        candidate.entryId(), null, candidate.claimId()));
            }
        }
        return result;
    }

    private boolean failed(Candidate candidate) {
        if (candidate.claimId() == null) return false;
        if (control.failedClaim(candidate.claimId(), candidate.memberId(), candidate.popupId(),
                candidate.ticketId(), candidate.entryId())) return true;
        var claim = candidate.pendingClaim();
        return claim != null && control.retireUnregisteredClaim(claim);
    }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
    static class Security {
        @Bean @Order(1)
        SecurityFilterChain queueServiceSecurity(HttpSecurity http,
                @Value("${popeye.queue.internal-secret:}") String secret) throws Exception {
            return InternalServiceSecurity.build(http, "/internal/queue/**", secret);
        }
    }
}
