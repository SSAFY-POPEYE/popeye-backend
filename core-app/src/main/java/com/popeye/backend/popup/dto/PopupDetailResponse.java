package com.popeye.backend.popup.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public record PopupDetailResponse(String code, Detail data) {

    public record Detail(String popupId, String name, String location, String description,
                         LocalDate operationStartDate, LocalDate operationEndDate, OffsetDateTime bookingOpensAt,
                         int maxCompanions, BookingStatus status, List<TimeSlot> timeSlots) {}

    public enum BookingStatus {
        UPCOMING, OPEN, SOLD_OUT
    }

    public record TimeSlot(String slotId, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
}
