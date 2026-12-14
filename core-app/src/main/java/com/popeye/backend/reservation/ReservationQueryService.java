package com.popeye.backend.reservation;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import com.popeye.backend.reservation.ReservationRepository.ReservationRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ReservationQueryService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final ReservationRepository reservations;

    ReservationQueryService(ReservationRepository reservations) {
        this.reservations = reservations;
    }

    /** Reservations stay readable after the popup is hidden or ended; ownership is the only filter. */
    @Transactional(readOnly = true)
    Optional<ReservationDetailResponse> findDetail(long reservationId, long memberId) {
        return reservations.findOwned(reservationId, memberId).map(row -> ReservationDetailResponse.of(toSummary(row)));
    }

    @Transactional(readOnly = true)
    MemberReservationListResponse findPage(long memberId, int page, int size) {
        long totalElements = reservations.countOwned(memberId);
        long totalPages = Math.ceilDiv(totalElements, size);
        List<ReservationSummary> items = page >= totalPages ? List.of()
                : reservations.findOwnedPage(memberId, size, (long) page * size).stream()
                        .map(ReservationQueryService::toSummary).toList();
        return new MemberReservationListResponse(MemberReservationListResponse.CODE,
                new MemberReservationListResponse.Data(items, page, size, totalElements, totalPages,
                        (long) page + 1 < totalPages));
    }

    private static ReservationSummary toSummary(ReservationRow row) {
        var booking = row.booking();
        return new ReservationSummary(Long.toString(booking.id()), booking.number(),
                new ReservationSummary.Popup(Long.toString(booking.popupId()), row.popupName(), row.location(),
                        row.maxCompanions()),
                new ReservationSummary.TimeSlot(Long.toString(booking.slotId()), seoul(row.startsAt()),
                        seoul(row.endsAt())),
                seoul(booking.createdAt()));
    }

    private static OffsetDateTime seoul(Instant instant) {
        return instant.atZone(SEOUL).toOffsetDateTime();
    }
}
