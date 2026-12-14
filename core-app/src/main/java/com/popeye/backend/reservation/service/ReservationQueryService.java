package com.popeye.backend.reservation.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;

import com.popeye.backend.reservation.dto.ReservationDetailResponse;
import com.popeye.backend.reservation.dto.ReservationSummary;
import com.popeye.backend.reservation.repository.ReservationRepository;
import com.popeye.backend.reservation.repository.ReservationRepository.ReservationRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationQueryService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final ReservationRepository reservations;

    public ReservationQueryService(ReservationRepository reservations) {
        this.reservations = reservations;
    }

    /** Reservations stay readable after the popup is hidden or ended; ownership is the only filter. */
    @Transactional(readOnly = true)
    public Optional<ReservationDetailResponse> findDetail(long reservationId, long memberId) {
        return reservations.findOwned(reservationId, memberId).map(row -> ReservationDetailResponse.of(toSummary(row)));
    }

    static ReservationSummary toSummary(ReservationRow row) {
        return new ReservationSummary(Long.toString(row.reservationId()), row.reservationNumber(),
                new ReservationSummary.Popup(Long.toString(row.popupId()), row.popupName(), row.location(),
                        row.maxCompanions()),
                new ReservationSummary.TimeSlot(Long.toString(row.slotId()), seoul(row.startsAt()),
                        seoul(row.endsAt())),
                seoul(row.createdAt()));
    }

    private static OffsetDateTime seoul(Instant instant) {
        return instant.atZone(SEOUL).toOffsetDateTime();
    }
}
