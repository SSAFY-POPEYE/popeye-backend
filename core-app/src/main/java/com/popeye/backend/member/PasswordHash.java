package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.springframework.stereotype.Component;

@Component
class PasswordHash {
    String encode(String password) {
        try {
            // Temporary policy requested by the team; revisit the password hashing algorithm later.
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(password.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("비밀번호 해시를 생성할 수 없습니다.", exception);
        }
    }
}
