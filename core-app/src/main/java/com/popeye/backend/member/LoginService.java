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

    LoginResult login(LoginRequest request) {
        var member = jdbc.sql("SELECT id, password_hash, name, role FROM users WHERE email = :email")
                .param("email", request.email())
                .query((row, index) -> new StoredMember(
                        row.getLong("id"), row.getString("password_hash"), row.getString("name"), row.getString("role")))
                .optional();
        // Perform password derivation for unknown emails too, without holding a database connection.
        boolean matches = passwords.matches(request.password(), member.map(StoredMember::passwordHash).orElse(dummyHash));
        if (member.isEmpty() || !matches) throw new LoginFailedException();
        var stored = member.orElseThrow();
        return new LoginResult(tokens.issue(stored.id()), tokens.ttlSeconds(),
                new MemberResponse(stored.id(), stored.name(), stored.role()));
    }

    private record StoredMember(long id, String passwordHash, String name, String role) {
        @Override
        public String toString() { return "StoredMember[redacted]"; }
    }

    record MemberResponse(long memberId, String name, String role) {}

    record LoginResult(String accessToken, long expiresInSeconds, MemberResponse member) {
        @Override
        public String toString() { return "LoginResult[redacted]"; }
    }
    static class LoginFailedException extends RuntimeException {}
}
