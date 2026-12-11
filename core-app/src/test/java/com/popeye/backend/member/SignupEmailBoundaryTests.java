package com.popeye.backend.member;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SignupEmailBoundaryTests {
    @Test
    void acceptsDotlessDomainUsingTheExistingEmailValidationPolicy() {
        // Given
        var request = new SignupRequest("a@b", "Example!123", "가입회원", "2000-01-01",
                "UNDISCLOSED", "01012345678");
        var clock = Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"), ZoneId.of("Asia/Seoul"));
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validation = new SignupValidation(factory.getValidator(), clock);
            // When
            LocalDate birthDate = validation.validate(request);
            // Then
            assertEquals(LocalDate.of(2000, 1, 1), birthDate);
        }
    }
}
