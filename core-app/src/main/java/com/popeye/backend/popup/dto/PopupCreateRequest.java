package com.popeye.backend.popup.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Validated values. Dates are Seoul calendar dates; instants include the supplied offset. */
public record PopupCreateRequest(String name, String location, String description,
        LocalDate operationStartDate, LocalDate operationEndDate, Instant bookingOpensAt,
        int maxCompanions, List<TimeSlot> timeSlots) {
    public record TimeSlot(Instant startsAt, Instant endsAt, int capacity) {}
}
