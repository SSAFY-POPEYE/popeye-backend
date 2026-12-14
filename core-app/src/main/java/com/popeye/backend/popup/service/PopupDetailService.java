package com.popeye.backend.popup.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import com.popeye.backend.popup.dto.PopupDetailResponse;
import com.popeye.backend.popup.dto.PopupDetailResponse.BookingStatus;
import com.popeye.backend.popup.dto.PopupDetailResponse.Detail;
import com.popeye.backend.popup.dto.PopupDetailResponse.TimeSlot;
import com.popeye.backend.popup.repository.PopupRepository;
import com.popeye.backend.popup.repository.PopupRepository.DetailRow;
import com.popeye.backend.popup.repository.PopupRepository.SlotRow;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PopupDetailService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PopupRepository popupRepository;
    private final Clock clock;

    public PopupDetailService(PopupRepository popupRepository, @Qualifier("applicationClock") Clock clock) {
        this.popupRepository = popupRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<PopupDetailResponse> findDetail(long popupId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return popupRepository.findPublicDetail(popupId, now)
                .map(popup -> toResponse(popup, popupRepository.findSlots(popupId), now));
    }

    private PopupDetailResponse toResponse(DetailRow popup, List<SlotRow> slots, Instant now) {
        List<TimeSlot> timeSlots = slots.stream()
                .map(slot -> new TimeSlot(Long.toString(slot.slotId()),
                        slot.startsAt().atZone(SEOUL).toOffsetDateTime(),
                        slot.endsAt().atZone(SEOUL).toOffsetDateTime()))
                .toList();
        return new PopupDetailResponse("POPUP_DETAIL", new Detail(Long.toString(popup.popupId()),
                popup.name(), popup.location(), popup.description(), popup.startDate(),
                popup.endsAt().minus(1, ChronoUnit.MICROS).atZone(SEOUL).toLocalDate(),
                popup.opensAt().atZone(SEOUL).toOffsetDateTime(), popup.maxCompanions(),
                bookingStatus(popup.opensAt(), slots, now), timeSlots));
    }

    private BookingStatus bookingStatus(Instant opensAt, List<SlotRow> slots, Instant now) {
        if (now.isBefore(opensAt)) {
            return BookingStatus.UPCOMING;
        }
        boolean hasAvailableSlot = slots.stream().anyMatch(slot -> slot.startsAt().isAfter(now) && slot.hasCapacity());
        return hasAvailableSlot ? BookingStatus.OPEN : BookingStatus.SOLD_OUT;
    }
}
