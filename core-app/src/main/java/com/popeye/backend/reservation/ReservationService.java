package com.popeye.backend.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.reservation.EntryAccessVerifier.Granted;
import com.popeye.backend.reservation.ReservationRepository.Booking;
import com.popeye.backend.reservation.ReservationRepository.Replay;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class ReservationService {

    private final ReservationRepository reservations;
    private final ReservationWriter writer;
    private final ObjectProvider<EntryAccessVerifier> verifiers;

    ReservationService(ReservationRepository reservations, ReservationWriter writer,
                       ObjectProvider<EntryAccessVerifier> verifiers) {
        this.reservations = reservations;
        this.writer = writer;
        this.verifiers = verifiers;
    }

    Outcome reserve(Command command, String token) {
        var replay = reservations.findByKey(command.memberId(), command.key());
        if (replay.isPresent()) {
            return replay(command, replay.get());
        }
        if (reservations.findByPopup(command.memberId(), command.popupId()).isPresent()) {
            return writer.confirm(command, Optional.empty());
        }

        var grant = verifyEntry(command, token);
        try {
            return writer.confirm(command, Optional.of(grant));
        } catch (DuplicateKeyException error) {
            // MySQL may roll back only the INSERT. The writer has already rolled back the whole transaction.
            var existing = reservations.findByKey(command.memberId(), command.key());
            if (existing.isPresent()) {
                return replay(command, existing.get());
            }
            if (reservations.findByPopup(command.memberId(), command.popupId()).isPresent()) {
                return writer.confirm(command, Optional.empty());
            }
            if (reservations.ticketUsed(grant.ticketId())) {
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
