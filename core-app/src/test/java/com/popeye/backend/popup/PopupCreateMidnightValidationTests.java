package com.popeye.backend.popup;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import com.popeye.backend.popup.service.PopupCreateValidation;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.popeye.backend.popup.PopupCreateContractSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class PopupCreateMidnightValidationTests {
    static Stream<Arguments> midnightEnds() {
        return Stream.of(
                Arguments.of("2030-06-03", "2030-06-03T23:00:00+09:00", "2030-06-04T00:00:00+09:00"),
                Arguments.of("2030-06-04", "2030-06-03T23:00:00+09:00", "2030-06-04T00:00:00+09:00"),
                Arguments.of("2030-06-03", "2030-06-03T14:00:00Z", "2030-06-03T15:00:00Z"));
    }

    @ParameterizedTest @MethodSource("midnightEnds")
    void acceptsNextMidnightIncludingLastOperatingDay(String lastDay, String start, String end) {
        // Given
        var body = validBody();
        body.put("operationEndDate", lastDay);
        body.put("timeSlots", List.of(slot(start, end, 1)));
        // When
        var request = PopupCreateValidation.parse(JSON.readTree(JSON.writeValueAsString(body)));
        // Then
        assertEquals(Instant.parse("2030-06-03T15:00:00Z"), request.timeSlots().getFirst().endsAt());
    }

    @ParameterizedTest @ValueSource(strings = {
            "2030-06-04T00:01:00+09:00", "2030-06-04T00:00:01+09:00",
            "2030-06-04T00:00:00.000001+09:00", "2030-06-05T00:00:00+09:00"})
    void rejectsCrossDayEndExceptExactFollowingMidnight(String end) {
        // Given
        var body = validBody();
        body.put("timeSlots", List.of(slot("2030-06-03T23:00:00+09:00", end, 1)));
        // When
        var failure = assertThrows(PopupCreateValidation.Invalid.class,
                () -> PopupCreateValidation.parse(JSON.readTree(JSON.writeValueAsString(body))));
        // Then
        assertTrue(failure.errors().stream().anyMatch(error -> error.field().equals("timeSlots[0].endsAt")));
    }
}
