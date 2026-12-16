package com.popeye.backend.queue;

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
    private final QueueControlRepository control;
    public QueueInternalController(QueueControlRepository control) { this.control = control; }
    public record Generation(String generation) {}
    public record Completion(long memberId, long popupId, String ticketId, String entryId, String reservationId) {}
    public record Candidate(long memberId, long popupId, String ticketId, String entryId) {}

    @GetMapping("/control") QueueControlRepository.Control control() { return control.control(); }
    @GetMapping("/context") QueueControlRepository.Context context(@RequestParam long memberId, @RequestParam long popupId) {
        return control.context(memberId, popupId);
    }
    @PostMapping("/pause") void pause(@RequestBody Generation body) { control.pause(body.generation()); }
    @PostMapping("/recover") QueueControlRepository.Control recover() {
        control.pause(control.control().generation());
        return control.prepareRecovery();
    }
    @PostMapping("/activate") void activate(@RequestBody Generation body) { control.activate(body.generation()); }
    @PostMapping("/claims") java.util.Map<String, String> claim(@RequestBody QueueControlRepository.Claim body) {
        return java.util.Map.of("claimId", control.recordClaim(body));
    }
    @PostMapping("/committed") boolean committed(@RequestBody Completion body) {
        return control.committed(body.memberId(), body.popupId(), body.ticketId(), body.entryId(), body.reservationId());
    }
    @PostMapping("/reconcile") java.util.List<Completion> reconcile(@RequestBody java.util.List<Candidate> candidates) {
        var result = new java.util.ArrayList<Completion>();
        for (var candidate : candidates) {
            var saved = control.reservation(candidate.memberId(), candidate.popupId());
            if (saved != null && saved.ticketId().equals(candidate.ticketId())) {
                control.committed(candidate.memberId(), candidate.popupId(), candidate.ticketId(), candidate.entryId(), saved.reservationId());
                result.add(new Completion(candidate.memberId(), candidate.popupId(), candidate.ticketId(), candidate.entryId(), saved.reservationId()));
            }
        }
        return result;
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
