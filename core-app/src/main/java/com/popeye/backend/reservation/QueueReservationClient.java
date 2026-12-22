package com.popeye.backend.reservation;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.popeye.auth.InternalServiceSecurity;
import com.popeye.backend.popup.dto.PopupValidationError;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty("popeye.queue.base-url")
@ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "false", matchIfMissing = true)
public class QueueReservationClient implements ReservationQueue {

    private static final JsonMapper JSON = new JsonMapper();
    private final RestClient client;
    private final boolean configured;

    QueueReservationClient(@Value("${popeye.queue.base-url}") String baseUrl,
                           @Value("${popeye.queue.internal-secret:}") String secret) {
        configured = !baseUrl.isBlank() && !secret.isBlank();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().requestFactory(factory)
                .baseUrl(configured ? baseUrl : "http://127.0.0.1")
                .defaultHeader(InternalServiceSecurity.HEADER, secret)
                .build();
    }

    @Override
    public Result verify(long memberId, long popupId, String entryToken, Instant observedAt) {
        try {
            var data = post("verify", new Verify(memberId, popupId, entryToken), Access.class);
            if (data == null || data.ticketId() == null) throw Failure.busy();
            return new Granted(data.ticketId(), Optional.ofNullable(data.expiresAt()));
        } catch (Failure failure) {
            return failure.verificationRejection();
        }
    }

    public Claim begin(ReservationService.Command command, String token) {
        var claim = post("begin", new Begin(command.memberId(), command.popupId(), token,
                command.key(), command.receivedAt()), Claim.class);
        if (claim == null || claim.claimId() == null || claim.ticketId() == null
                || claim.entryId() == null || claim.receivedAt() == null) throw Failure.busy();
        return claim;
    }

    public void committed(ReservationService.Command command, Claim claim, long reservationId) {
        post("committed", new Completion(command.memberId(), command.popupId(), claim.ticketId(),
                claim.entryId(), Long.toString(reservationId)), Void.class);
    }

    public void failed(ReservationService.Command command, Claim claim) {
        post("failed", new Failed(command.memberId(), command.popupId(), claim.ticketId(),
                claim.entryId(), claim.claimId()), Void.class);
    }

    private <T> T post(String action, Object body, Class<T> responseType) {
        if (!configured) throw Failure.busy();
        try {
            return client.post().uri("/internal/queue/reservations/" + action)
                    .body(body).retrieve().body(responseType);
        } catch (RestClientResponseException error) {
            throw rejection(error);
        } catch (RestClientException error) {
            throw Failure.busy();
        }
    }

    private static Failure rejection(RestClientResponseException error) {
        String code;
        try {
            code = JSON.readTree(error.getResponseBodyAsByteArray()).path("code").asString();
        } catch (RuntimeException ignored) {
            return Failure.busy();
        }
        return rejection(code);
    }

    static Failure rejection(String code) {
        return switch (code) {
            case "NOT_ENTERED" -> new Failure(HttpStatus.FORBIDDEN, code, "해당 팝업에 입장해 주세요.");
            case "ENTRY_EXPIRED" -> new Failure(HttpStatus.FORBIDDEN, code, "예약 가능 시간이 지났어요.");
            case "POPUP_NOT_FOUND" -> new Failure(HttpStatus.NOT_FOUND, code, "찾을 수 없는 팝업이에요.");
            case "ENTRY_NOT_STARTED" -> new Failure(HttpStatus.CONFLICT, code, "예약 제한 시간을 먼저 시작해 주세요.");
            case "REQUEST_IN_PROGRESS" -> new Failure(HttpStatus.CONFLICT, code, "이미 예약을 처리하고 있어요.");
            case "ALREADY_RESERVED" -> new Failure(HttpStatus.CONFLICT, code, "이미 예약한 팝업이에요.");
            default -> Failure.busy();
        };
    }

    record Claim(UUID claimId, UUID ticketId, UUID entryId, Instant receivedAt, String generation) {}
    private record Access(UUID ticketId, Instant expiresAt) {}
    private record Verify(long memberId, long popupId, String entryToken) {}
    private record Begin(long memberId, long popupId, String entryToken, UUID requestKey, Instant receivedAt) {}
    private record Completion(long memberId, long popupId, UUID ticketId, UUID entryId, String reservationId) {}
    private record Failed(long memberId, long popupId, UUID ticketId, UUID entryId, UUID claimId) {}

    public static final class Failure extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        private Failure(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        static Failure busy() {
            return new Failure(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_BUSY", "잠시 후 같은 요청을 다시 시도해 주세요.");
        }

        Rejection verificationRejection() {
            return switch (code) {
                case "NOT_ENTERED" -> Rejection.NOT_ENTERED;
                case "ENTRY_EXPIRED" -> Rejection.ENTRY_EXPIRED;
                default -> throw this;
            };
        }

        boolean mayHaveConcurrentReservation() {
            return code.equals("ALREADY_RESERVED") || code.equals("REQUEST_IN_PROGRESS");
        }

        public ResponseEntity<PopupValidationError> response() {
            var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
            if (status == HttpStatus.SERVICE_UNAVAILABLE) response.header(HttpHeaders.RETRY_AFTER, "1");
            return response.body(new PopupValidationError(code, getMessage(), List.of()));
        }
    }
}
