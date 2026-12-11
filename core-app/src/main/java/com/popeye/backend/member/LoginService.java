package com.popeye.backend.member;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class LoginService {
    private final JdbcClient jdbc;
    private final PasswordHash passwords;
    private final AccessTokenIssuer tokens;
    private final String dummyHash;

    LoginService(JdbcClient jdbc, PasswordHash passwords, AccessTokenIssuer tokens) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.tokens = tokens;
        this.dummyHash = passwords.encode("login-dummy-password");
    }

    LoginResponse login(LoginRequest request) {
        var member = jdbc.sql("SELECT id, password_hash, name FROM users WHERE email = :email")
                .param("email", request.email())
                .query((row, index) -> new StoredMember(
                        row.getLong("id"), row.getString("password_hash"), row.getString("name")))
                .optional();
        // Perform password derivation for unknown emails too, without holding a database connection.
        boolean matches = passwords.matches(request.password(), member.map(StoredMember::passwordHash).orElse(dummyHash));
        if (member.isEmpty() || !matches) throw new LoginFailedException();
        var stored = member.orElseThrow();
        return new LoginResponse(tokens.issue(stored.id()), new MemberResponse(stored.id(), stored.name()));
    }

    private record StoredMember(long id, String passwordHash, String name) {
        @Override
        public String toString() { return "StoredMember[redacted]"; }
    }

    record MemberResponse(long memberId, String name) {}
    record LoginResponse(String accessToken, MemberResponse member) {
        @Override
        public String toString() { return "LoginResponse[redacted]"; }
    }
    static class LoginFailedException extends RuntimeException {}
}
