package com.popeye.backend.member;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Independent test encoder; never use production PasswordHash to manufacture expected fixtures. */
final class BcryptTestPasswords {
    static final BCryptPasswordEncoder ENCODER =
            new BCryptPasswordEncoder(BCryptPasswordEncoder.BCryptVersion.$2B, 10);

    private BcryptTestPasswords() {}

    static String encode(String password) { return ENCODER.encode(password); }
}
