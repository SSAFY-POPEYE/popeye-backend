package com.popeye.backend.popup.service;

import java.time.Instant;

import com.popeye.backend.popup.dto.BookingStatus;

final class BookingStatusPolicy {

    private BookingStatusPolicy() {}

    static BookingStatus of(Instant opensAt, boolean hasFutureSlotWithCapacity, Instant now) {
        if (now.isBefore(opensAt)) {
            return BookingStatus.UPCOMING;
        }
        return hasFutureSlotWithCapacity ? BookingStatus.OPEN : BookingStatus.SOLD_OUT;
    }
}
