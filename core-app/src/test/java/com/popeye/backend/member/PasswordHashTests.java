package com.popeye.backend.member;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHashTests {
    private final PasswordHash passwords = new PasswordHash();

    @ParameterizedTest
    @ValueSource(strings = {"x", "12345678901234567", "한글", "ab\tcd", " padded "})
    void verifiesIndependentPbkdf2FixtureWithoutApplyingSignupPasswordRules(String password) throws Exception {
        // Given: derive the fixture independently of production encode/matches.
        byte[] salt = java.util.HexFormat.of().parseHex("00112233445566778899aabbccddeeff");
        var specification = new javax.crypto.spec.PBEKeySpec(password.toCharArray(), salt, 600_000, 256);
        byte[] hash;
        try {
            hash = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(specification).getEncoded();
        } finally {
            specification.clearPassword();
        }
        var base64 = java.util.Base64.getEncoder();
        String stored = "pbkdf2-sha256$600000$" + base64.encodeToString(salt) + "$" + base64.encodeToString(hash);
        // When / Then
        assertTrue(passwords.matches(password, stored));
        assertFalse(passwords.matches(password + "!", stored));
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
        for (String encoded : new String[] {"", "plain-text", "bcrypt$600000$abc$abc",
                "pbkdf2-sha256$0$abc$abc", "pbkdf2-sha256$600000$!$!",
                "pbkdf2-sha256$2147483647$abc$abc", "pbkdf2-sha256$600000$AA==$AA=="}) {
            assertFalse(passwords.matches("Example!123", encoded));
        }
        assertFalse(passwords.matches("Example!123", null));
    }
}
