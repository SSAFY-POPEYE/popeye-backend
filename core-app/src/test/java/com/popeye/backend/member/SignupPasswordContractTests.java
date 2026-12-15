package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;
import java.util.stream.Stream;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** API-01: minimum 8 characters, maximum 72 UTF-8 bytes, no Hangul or whitespace. Refs #57. */
class SignupPasswordContractTests {
    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T16:00:00Z"), ZoneId.of("UTC"));
    private final SignupValidation validation = new SignupValidation(FACTORY.getValidator(), CLOCK);
    @AfterAll static void closeValidatorFactory() { FACTORY.close(); }

    static Stream<Arguments> accepted() {
        return Stream.of(Arguments.of("12345678", 8), Arguments.of("a".repeat(17), 17),
                Arguments.of("a".repeat(71), 71), Arguments.of("a".repeat(72), 72),
                Arguments.of("!@#$%^&*", 8), Arguments.of("ABCDEFGH", 8),
                Arguments.of("😀".repeat(18), 72), Arguments.of("a".repeat(68) + "😀", 72));
    }

    @ParameterizedTest(name = "accepted raw password {index}") @MethodSource("accepted")
    void acceptsAtLeastEightCharactersWithin72BytesWithoutChangingRawPassword(String password, int bytes) {
        // Given
        assertEquals(bytes, password.getBytes(StandardCharsets.UTF_8).length);
        var request = request(password);
        // When / Then
        assertDoesNotThrow(() -> validation.validate(request));
        assertEquals(password, request.password());
    }

    static Stream<Arguments> rejected() {
        return Stream.of(Arguments.of("1234567", 7), Arguments.of("a".repeat(73), 73),
                Arguments.of("한".repeat(24) + "a", 73), Arguments.of("😀".repeat(18) + "a", 73),
                Arguments.of("한".repeat(25), 75), Arguments.of("😀".repeat(19), 76),
                Arguments.of("a".repeat(129), 129),
                Arguments.of("한".repeat(24), 72), Arguments.of("비밀번호가나다라", 24),
                Arguments.of("abcdefgh한", 11), Arguments.of("abcdefgh\u1100", 11),
                Arguments.of("abcdefghㄱ", 11),
                Arguments.of(" Example!123", 12), Arguments.of("Example!123 ", 12),
                Arguments.of("abcd efgh", 9), Arguments.of("abcd\tefgh", 9),
                Arguments.of("abcd\nefgh", 9), Arguments.of("abcd\refgh", 9),
                Arguments.of("abcd\u00a0efgh", 10), Arguments.of("abcd\u3000efgh", 11));
    }

    @ParameterizedTest(name = "rejected password boundary {index}") @MethodSource("rejected")
    void rejectsShortOversizedHangulOrWhitespacePasswordsBeforeHashingOrDatabaseWork(String password, int bytes) {
        // Given
        assertEquals(bytes, password.getBytes(StandardCharsets.UTF_8).length);
        var hashes = mock(PasswordHash.class);
        var jdbc = mock(JdbcClient.class);
        var service = new SignupService(validation, hashes, jdbc);
        // When
        var exception = assertThrows(SignupValidation.InvalidSignupException.class, () -> service.signup(request(password)));
        // Then
        assertTrue(exception.fieldErrors().stream().anyMatch(error -> error.field().equals("password")));
        verifyNoInteractions(hashes, jdbc);
    }

    @Test
    void normalizesEmailWithLocaleIndependentLowercaseAndTrimsName() {
        // Given
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            // When
            var request = new SignupRequest("  API01-I@EXAMPLE.TEST  ", "Example!123", "  Member  ",
                    "2000-01-01", "UNDISCLOSED", "01012345678");
            // Then
            assertEquals("api01-i@example.test", request.email());
            assertEquals("Member", request.name());
        } finally { Locale.setDefault(previous); }
    }

    private static SignupRequest request(String password) {
        return new SignupRequest("api01-password@example.test", password, "Member", "2000-01-01",
                "UNDISCLOSED", "01012345678");
    }
}
