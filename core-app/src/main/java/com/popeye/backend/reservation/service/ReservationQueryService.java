package com.popeye.backend.reservation.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import com.popeye.backend.reservation.dto.MyReservationListResponse;
import com.popeye.backend.reservation.dto.MyReservationListResponse.Data;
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

    @Transactional(readOnly = true)
    public MyReservationListResponse findPage(long memberId, int page, int size) {
        long totalElements = reservations.countOwned(memberId);
        long totalPages = Math.ceilDiv(totalElements, size);
        if (page >= totalPages) {
            return MyReservationListResponse.of(new Data(List.of(), page, size, totalElements, totalPages, false));
        }

        List<ReservationSummary> items = reservations.findOwnedPage(memberId, size, (long) page * size).stream()
                .map(ReservationQueryService::toSummary)
                .toList();
        boolean hasNext = (long) page + 1 < totalPages;
        return MyReservationListResponse.of(new Data(items, page, size, totalElements, totalPages, hasNext));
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
