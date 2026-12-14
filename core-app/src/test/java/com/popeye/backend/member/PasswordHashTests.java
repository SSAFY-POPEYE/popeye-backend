package com.popeye.backend.member;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHashTests {
    private final PasswordHash passwords = new PasswordHash();

    @ParameterizedTest
    @ValueSource(strings = {"x", "12345678901234567", "한글", "ab\tcd", " padded "})
    void verifiesIndependentBcryptFixtureWithoutApplyingSignupPasswordRules(String password) {
        // Given
        String stored = BcryptTestPasswords.encode(password);
        // When / Then
        assertTrue(passwords.matches(password, stored));
        assertFalse(passwords.matches(password + "!", stored));
    }

    @Test
    void encodesNewPasswordsAsBcrypt2bWithCostExactly10AndRandomSalt() {
        // Given
        String password = "Example!123";
        // When
        String first = passwords.encode(password);
        String second = passwords.encode(password);
        // Then
        assertTrue(first.matches("\\$2b\\$10\\$[./A-Za-z0-9]{53}"), "New hashes must be raw $2b$10$ bcrypt");
        assertTrue(second.matches("\\$2b\\$10\\$[./A-Za-z0-9]{53}"));
        assertEquals(60, first.length());
        assertNotEquals(first, second);
        assertTrue(BcryptTestPasswords.ENCODER.matches(password, first));
        assertTrue(BcryptTestPasswords.ENCODER.matches(password, second));
    }

    static Stream<String> seventyTwoBytePasswords() {
        return Stream.of("a".repeat(72), "한".repeat(24), "😀".repeat(18), "a".repeat(68) + "😀");
    }

    @ParameterizedTest @MethodSource("seventyTwoBytePasswords")
    void verifiesEveryByteAtThe72ByteBoundary(String password) {
        // Given
        assertEquals(72, password.getBytes(StandardCharsets.UTF_8).length);
        String stored = BcryptTestPasswords.encode(password);
        int lastCodePoint = password.codePointBefore(password.length());
        String replacement = lastCodePoint == '한' ? "글" : lastCodePoint == 0x1F600 ? "😁" : "b";
        String different = password.substring(0, password.offsetByCodePoints(password.length(), -1)) + replacement;
        assertEquals(72, different.getBytes(StandardCharsets.UTF_8).length);
        // When / Then
        assertTrue(passwords.matches(password, stored));
        assertFalse(passwords.matches(different, stored));
    }

    @Test
    void rejectsWellFormedPbkdf2HashWithoutLegacyCompatibility() throws Exception {
        // Given: a valid old-format hash, rather than malformed data.
        byte[] salt = new byte[16];
        var specification = new javax.crypto.spec.PBEKeySpec("Example!123".toCharArray(), salt, 600_000, 256);
        byte[] hash;
        try {
            hash = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(specification).getEncoded();
        } finally { specification.clearPassword(); }
        var base64 = java.util.Base64.getEncoder();
        String stored = "pbkdf2-sha256$600000$" + base64.encodeToString(salt) + "$" + base64.encodeToString(hash);
        // When / Then
        assertFalse(passwords.matches("Example!123", stored));
    }

    @Test
    void verifiesExistingHashWithoutChangingPassword() {
        // Given
        String encoded = passwords.encode("Example!123");
        // When / Then
        assertTrue(passwords.matches("Example!123", encoded));
        assertFalse(passwords.matches("example!123", encoded));
        assertFalse(passwords.matches(" Example!123", encoded));
        assertFalse(passwords.matches("Example!123 ", encoded));
    }

    @Test
    void rejectsInvalidStoredHashes() {
        // Given / When / Then
        for (String encoded : new String[] {"", "plain-text", "$2b$10$invalid", "$2z$10$invalid",
                "{noop}Example!123", "{bcrypt}$2b$10$invalid", "bcrypt$600000$abc$abc",
                "pbkdf2-sha256$0$abc$abc", "pbkdf2-sha256$600000$!$!",
                "pbkdf2-sha256$2147483647$abc$abc", "pbkdf2-sha256$600000$AA==$AA=="}) {
            assertFalse(passwords.matches("Example!123", encoded));
        }
        assertFalse(passwords.matches("Example!123", null));
    }
}
