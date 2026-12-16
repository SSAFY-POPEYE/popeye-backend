package com.popeye.backend.popup.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import com.popeye.backend.popup.dto.HostPopupDetailResponse;
import com.popeye.backend.popup.dto.HostPopupDetailResponse.Detail;
import com.popeye.backend.popup.dto.HostPopupDetailResponse.TimeSlot;
import com.popeye.backend.popup.dto.HostPopupListResponse.Status;
import com.popeye.backend.popup.repository.PopupRepository;
import com.popeye.backend.popup.repository.PopupRepository.OwnedSlotRow;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HostPopupDetailService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PopupRepository popups;
    private final Clock clock;

    public HostPopupDetailService(PopupRepository popups, @Qualifier("applicationClock") Clock clock) {
        this.popups = popups;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<HostPopupDetailResponse> findDetail(long memberId, long popupId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return popups.findOwnedDetail(memberId, popupId).map(popup -> {
            var slots = popups.findOwnedSlots(memberId, popupId, now);
            var timeSlots = slots.stream().map(slot -> new TimeSlot(Long.toString(slot.slotId()),
                    slot.startsAt().atZone(SEOUL).toOffsetDateTime(),
                    slot.endsAt().atZone(SEOUL).toOffsetDateTime(), slot.capacity())).toList();
            Status status = !now.isBefore(popup.endsAt()) ? Status.ENDED
                    : Status.valueOf(BookingStatusPolicy.of(popup.opensAt(),
                            slots.stream().anyMatch(OwnedSlotRow::available), now).name());
            return new HostPopupDetailResponse("HOST_POPUP_DETAIL", new Detail(Long.toString(popup.popupId()),
                    popup.name(), popup.location(), popup.description(), popup.startDate(),
                    popup.endsAt().minus(1, ChronoUnit.MICROS).atZone(SEOUL).toLocalDate(),
                    popup.opensAt().atZone(SEOUL).toOffsetDateTime(), popup.maxCompanions(), status, timeSlots,
                    popup.createdAt().truncatedTo(ChronoUnit.SECONDS).atZone(SEOUL).toOffsetDateTime()));
        });
    }
}
