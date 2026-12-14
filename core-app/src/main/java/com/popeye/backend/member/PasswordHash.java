package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class PasswordHash {
    private static final int MAX_PASSWORD_BYTES = 72;
    private static final Pattern STORED_HASH = Pattern.compile("\\$2b\\$10\\$[./A-Za-z0-9]{53}");
    private final BCryptPasswordEncoder encoder =
            new BCryptPasswordEncoder(BCryptPasswordEncoder.BCryptVersion.$2B, 10);

    boolean matches(String password, String encoded) {
        if (password == null || encoded == null
                || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES
                || !STORED_HASH.matcher(encoded).matches()) return false;
        try {
            return encoder.matches(password, encoded);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    String encode(String password) {
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new IllegalArgumentException("Password must be at most 72 UTF-8 bytes");
        }
        return encoder.encode(password);
    }
}
