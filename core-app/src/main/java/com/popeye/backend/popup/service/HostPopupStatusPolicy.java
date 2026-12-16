package com.popeye.backend.popup.service;

import java.time.Instant;

import com.popeye.backend.popup.dto.HostPopupListResponse.Status;

final class HostPopupStatusPolicy {

    private HostPopupStatusPolicy() {}

    static Status of(Instant endsAt, Instant opensAt, boolean hasAvailableSlot, Instant now) {
        if (!now.isBefore(endsAt)) {
            return Status.ENDED;
        }
        return switch (BookingStatusPolicy.of(opensAt, hasAvailableSlot, now)) {
            case UPCOMING -> Status.UPCOMING;
            case OPEN -> Status.OPEN;
            case SOLD_OUT -> Status.SOLD_OUT;
        };
    }
}
