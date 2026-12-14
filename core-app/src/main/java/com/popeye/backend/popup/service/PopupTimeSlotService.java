package com.popeye.backend.popup.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import com.popeye.backend.popup.dto.PopupTimeSlotsResponse.Data;
import com.popeye.backend.popup.dto.PopupTimeSlotsResponse.Status;
import com.popeye.backend.popup.dto.PopupTimeSlotsResponse.TimeSlot;
import com.popeye.backend.popup.repository.PopupRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PopupTimeSlotService {

    private static final DateTimeFormatter SEOUL_TIME =
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneId.of("Asia/Seoul"));

    private final PopupRepository popups;

    public PopupTimeSlotService(PopupRepository popups) {
        this.popups = popups;
    }

    @Transactional(readOnly = true)
    public Optional<Data> findBookableSlots(long popupId, Instant observedAt) {
        return popups.findPublicDetail(popupId, observedAt).map(popup -> {
            var slots = popups.findBookableSlots(popupId, observedAt, popup.endsAt()).stream()
                    .map(slot -> new TimeSlot(Long.toString(slot.slotId()), SEOUL_TIME.format(slot.startsAt()),
                            SEOUL_TIME.format(slot.endsAt()), slot.remainingCapacity(),
                            slot.remainingCapacity() == 0 ? Status.SOLD_OUT : Status.AVAILABLE))
                    .toList();
            return new Data(Long.toString(popupId), popup.maxCompanions(), slots, SEOUL_TIME.format(observedAt));
        });
    }
}
