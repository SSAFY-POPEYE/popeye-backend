package com.popeye.backend.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.queue.QueueControlRepository;
import com.popeye.backend.reservation.EntryAccessVerifier.Granted;
import com.popeye.backend.reservation.QueueReservationClient.Claim;
import com.popeye.backend.reservation.ReservationRepository.Booking;
import com.popeye.backend.reservation.ReservationRepository.Replay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class ReservationService {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationService.class);

    private final ReservationRepository reservations;
    private final ReservationWriter writer;
    private final ObjectProvider<EntryAccessVerifier> verifiers;
    private final ObjectProvider<QueueReservationClient> queueClients;
    private final QueueControlRepository queueControl;

    ReservationService(ReservationRepository reservations, ReservationWriter writer,
                       ObjectProvider<EntryAccessVerifier> verifiers, ObjectProvider<QueueReservationClient> queueClients,
                       QueueControlRepository queueControl) {
        this.reservations = reservations;
        this.writer = writer;
        this.verifiers = verifiers;
        this.queueClients = queueClients;
        this.queueControl = queueControl;
    }

    Outcome reserve(Command command, String token) {
        var existing = existingOutcome(command);
        if (existing.isPresent()) return existing.get();

        var queue = queueClients.getIfAvailable();
        if (queue != null) return reserveWithQueue(command, token, queue);

        var grant = verifyEntry(command, token);
        return write(command, grant.ticketId(), Optional.empty());
    }

    private Outcome reserveWithQueue(Command command, String token, QueueReservationClient queue) {
        Claim claim;
        try {
            claim = queue.begin(command, token);
        } catch (QueueReservationClient.Failure failure) {
            if (failure.mayHaveConcurrentReservation()) {
                var existing = existingOutcome(command);
                if (existing.isPresent()) return existing.get();
            }
            throw failure;
        }

        var accepted = new Command(command.memberId(), command.popupId(), command.slotId(), command.key(), claim.receivedAt());
        Outcome outcome;
        try {
            outcome = write(accepted, claim.ticketId(), Optional.of(claim));
        } catch (RuntimeException failure) {
            settleFailedClaim(command, claim, queue);
            throw failure;
        }

        if (outcome.created()) {
            try {
                queue.committed(command, claim, outcome.booking().id());
            } catch (QueueReservationClient.Failure failure) {
                // The admission worker reconciles missed notifications from the durable reservation.
                LOG.warn("Queue completion delivery failed for reservation {}", outcome.booking().id());
            }
        } else {
            settleFailedClaim(command, claim, queue);
        }
        return outcome;
    }

    private void settleFailedClaim(Command command, Claim claim, QueueReservationClient queue) {
        try {
            if (queueControl.failClaim(claim.claimId())) queue.failed(command, claim);
        } catch (RuntimeException failure) {
            // A failed delivery can be replayed by the admission worker once MySQL records the outcome.
            LOG.warn("Queue failure settlement was interrupted for claim {}", claim.claimId());
        }
    }

    private Optional<Outcome> existingOutcome(Command command) {
        var replay = reservations.findByKey(command.memberId(), command.key());
        if (replay.isPresent()) return Optional.of(replay(command, replay.get()));
        if (reservations.findByPopup(command.memberId(), command.popupId()).isPresent()) {
            return Optional.of(writer.confirm(command, Optional.empty(), Optional.empty()));
        }
        return Optional.empty();
    }

    private Outcome write(Command command, UUID ticketId, Optional<Claim> claim) {
        try {
            return writer.confirm(command, Optional.of(ticketId), claim);
        } catch (DuplicateKeyException error) {
            // MySQL may roll back only the INSERT. The writer has already rolled back the whole transaction.
            var existing = reservations.findByKey(command.memberId(), command.key());
            if (existing.isPresent()) {
                return replay(command, existing.get());
            }
            if (reservations.findByPopup(command.memberId(), command.popupId()).isPresent()) {
                return writer.confirm(command, Optional.empty(), Optional.empty());
            }
            if (reservations.ticketUsed(ticketId)) {
                throw Failure.notEntered();
            }
            throw error;
        }
    }

    private Granted verifyEntry(Command command, String token) {
        var verifier = verifiers.getIfAvailable();
        if (verifier == null) {
            throw new Failure(HttpStatus.NOT_IMPLEMENTED, "NOT_IMPLEMENTED", "아직 예약할 수 없어요.");
        }
        var grant = switch (verifier.verify(command.memberId(), command.popupId(), token, command.receivedAt())) {
            case EntryAccessVerifier.Rejection.NOT_ENTERED -> throw Failure.notEntered();
            case EntryAccessVerifier.Rejection.ENTRY_EXPIRED -> throw Failure.entryExpired();
            case Granted verified -> verified;
        };
        Instant expiresAt = grant.reservationExpiresAt().orElseThrow(() -> new Failure(
                HttpStatus.CONFLICT, "ENTRY_NOT_STARTED", "예약 제한 시간을 먼저 시작해 주세요."));
        if (!command.receivedAt().isBefore(expiresAt)) {
            throw Failure.entryExpired();
        }
        return grant;
    }

    static Outcome replay(Command command, Replay replay) {
        if (command.popupId() != replay.booking().popupId() || command.slotId() != replay.requestedSlotId()) {
            throw new Failure(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                    "이미 다른 예약 요청에 사용한 키예요.");
        }
        return new Outcome(replay.booking(), false);
    }

    record Command(long memberId, long popupId, long slotId, UUID key, Instant receivedAt) {}

    record Outcome(Booking booking, boolean created) {}

    static final class Failure extends RuntimeException {

        private final HttpStatus status;
        private final String code;

        Failure(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        HttpStatus status() {
            return status;
        }

        String code() {
            return code;
        }

        static Failure notEntered() {
            return new Failure(HttpStatus.FORBIDDEN, "NOT_ENTERED", "해당 팝업에 입장해 주세요.");
        }

        static Failure entryExpired() {
            return new Failure(HttpStatus.FORBIDDEN, "ENTRY_EXPIRED", "예약 가능 시간이 지났어요.");
        }
    }
}
