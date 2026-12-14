package com.popeye.backend.popup.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.popeye.backend.popup.dto.BookingStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BookingStatusPolicyTests {

    private static final Instant OPENS_AT = Instant.parse("2030-06-01T11:00:00Z");

    @Test
    void returnsUpcomingOneMicrosecondBeforeOpeningEvenWhenASlotHasCapacity() {
        assertThat(BookingStatusPolicy.of(OPENS_AT, true, OPENS_AT.minus(1, ChronoUnit.MICROS)))
                .isEqualTo(BookingStatus.UPCOMING);
    }

    @Test
    void returnsOpenAtTheOpeningInstantWhenAFutureSlotHasCapacity() {
        assertThat(BookingStatusPolicy.of(OPENS_AT, true, OPENS_AT))
                .isEqualTo(BookingStatus.OPEN);
    }

    @Test
    void returnsSoldOutAfterOpeningWhenNoFutureSlotHasCapacity() {
        assertThat(BookingStatusPolicy.of(OPENS_AT, false, OPENS_AT.plus(1, ChronoUnit.MICROS)))
                .isEqualTo(BookingStatus.SOLD_OUT);
    }
}
