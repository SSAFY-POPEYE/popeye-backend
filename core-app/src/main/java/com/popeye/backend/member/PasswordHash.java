package com.popeye.backend.member;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.springframework.stereotype.Component;

@Component
class PasswordHash {
    private static final int ITERATIONS = 600_000;
    private final SecureRandom random = new SecureRandom();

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
