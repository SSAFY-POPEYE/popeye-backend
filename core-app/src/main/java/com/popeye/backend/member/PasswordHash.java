package com.popeye.backend.member;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.springframework.stereotype.Component;

@Component
class PasswordHash {
    private static final int ITERATIONS = 600_000;
    private final SecureRandom random = new SecureRandom();

    boolean matches(String password, String encoded) {
        if (password == null || encoded == null) return false;
        String[] parts = encoded.split("\\$", -1);
        // Only the existing API-01 format is supported. Bound the work factor before deriving a key.
        if (parts.length != 4 || !parts[0].equals("pbkdf2-sha256")
                || !parts[1].equals(Integer.toString(ITERATIONS))) return false;
        try {
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            if (salt.length != 16 || expected.length != 32) return false;
            var specification = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
            try {
                byte[] actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(specification).getEncoded();
                return MessageDigest.isEqual(expected, actual);
            } finally {
                specification.clearPassword();
            }
        } catch (IllegalArgumentException exception) {
            return false;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Cannot verify password hash", exception);
        }
    }

    String encode(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        var specification = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
        try {
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(specification).getEncoded();
            var base64 = Base64.getEncoder();
            return "pbkdf2-sha256$" + ITERATIONS + "$" + base64.encodeToString(salt)
                    + "$" + base64.encodeToString(hash);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("비밀번호 해시를 생성할 수 없습니다.", exception);
        } finally {
            specification.clearPassword();
        }
    }
}
