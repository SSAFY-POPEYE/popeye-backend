package com.popeye.backend.reservation;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.popup.repository.PopupRepository;
import com.popeye.backend.popup.repository.PopupRepository.ReservationSlot;
import com.popeye.backend.queue.QueueControlRepository;
import com.popeye.backend.reservation.QueueReservationClient.Claim;
import com.popeye.backend.reservation.ReservationService.Command;
import com.popeye.backend.reservation.ReservationService.Failure;
import com.popeye.backend.reservation.ReservationService.Outcome;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class ReservationWriter {

    private final ReservationRepository reservations;
    private final PopupRepository popups;
    private final Clock clock;
    private final QueueControlRepository queueControl;

    ReservationWriter(ReservationRepository reservations, PopupRepository popups, QueueControlRepository queueControl,
                      @Qualifier("applicationClock") Clock clock) {
        this.reservations = reservations;
        this.popups = popups;
        this.clock = clock;
        this.queueControl = queueControl;
    }

    // Use nonlocking reservation lookups for missing keys. The member, slot and claim rows
    // are locked explicitly, and the database still enforces unique reservation keys.
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Outcome confirm(Command command, Optional<UUID> ticket, Optional<Claim> claim) {
        // Serialize requests for one member even when they select different slots.
        if (!reservations.lockMember(command.memberId())) {
            throw new Failure(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요해요.");
        }

        // Lock the selected slot through the inventory update and reservation insert.
        var slot = ticket.flatMap(ignored -> popups.lockReservationSlot(
                command.popupId(), command.slotId(), command.receivedAt()));
        var replay = reservations.findByKey(command.memberId(), command.key());
        if (replay.isPresent()) {
            return ReservationService.replay(command, replay.get());
        }
        var existing = reservations.findByPopup(command.memberId(), command.popupId());
        if (existing.isPresent()) {
            reservations.recordAlias(command.memberId(), command.key(), existing.get().id(), command.slotId());
            return new Outcome(existing.get(), false);
        }

        UUID ticketId = ticket.orElseThrow(Failure::notEntered);
        claim.ifPresent(accepted -> {
            if (!queueControl.lockPendingClaim(accepted.claimId(), command.memberId(), command.popupId(),
                    command.key(), ticketId, accepted.entryId())) {
                throw QueueReservationClient.Failure.busy();
            }
        });
        checkSlot(command, slot);
        popups.incrementBookingCount(command.popupId(), command.slotId());
        var booking = reservations.insert(command, ticketId, reservationNumber(),
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        claim.ifPresent(accepted -> queueControl.commitClaim(accepted.claimId()));
        return new Outcome(booking, true);
    }

    private void checkSlot(Command command, Optional<ReservationSlot> slot) {
        if (slot.isEmpty()) {
            if (popups.findPublicDetail(command.popupId(), command.receivedAt()).isEmpty()) {
                throw new Failure(HttpStatus.NOT_FOUND, "POPUP_NOT_FOUND", "찾을 수 없는 팝업이에요.");
            }
            throw new Failure(HttpStatus.NOT_FOUND, "TIME_SLOT_NOT_FOUND", "찾을 수 없는 시간대예요.");
        }
        if (!slot.get().available()) {
            if (!popups.hasReservableSlot(command.popupId(), command.receivedAt())) {
                throw new Failure(HttpStatus.CONFLICT, "POPUP_SOLD_OUT", "예약할 수 있는 시간대가 없어요.");
            }
            throw new Failure(HttpStatus.CONFLICT, "SLOT_SOLD_OUT", "선택한 시간대가 마감됐어요.");
        }
    }

    private static String reservationNumber() {
        String random = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        return "PE-" + random.toUpperCase(Locale.ROOT);
    }
}
