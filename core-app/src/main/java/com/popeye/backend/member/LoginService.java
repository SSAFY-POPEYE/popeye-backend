package com.popeye.backend.member;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import io.swagger.v3.oas.annotations.media.Schema;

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
        var member = jdbc.sql("SELECT id, password_hash, name, role FROM users WHERE email = :email")
                .param("email", request.email())
                .query((row, index) -> new StoredMember(
                        row.getLong("id"), row.getString("password_hash"), row.getString("name"), row.getString("role")))
                .optional();
        // Perform password derivation for unknown emails too, without holding a database connection.
        boolean matches = passwords.matches(request.password(), member.map(StoredMember::passwordHash).orElse(dummyHash));
        if (member.isEmpty() || !matches) throw new LoginFailedException();
        var stored = member.orElseThrow();
        return new LoginResponse(tokens.issue(stored.id()), new MemberResponse(stored.id(), stored.name(), stored.role()));
    }

    private record StoredMember(long id, String passwordHash, String name, String role) {
        @Override
        public String toString() { return "StoredMember[redacted]"; }
    }

    @Schema(name = "LoginMemberResponse", description = "로그인한 회원의 기본 정보")
    record MemberResponse(
            @Schema(example = "1") long memberId,
            @Schema(example = "가입회원") String name,
            @Schema(example = "USER", allowableValues = {"USER", "ADMIN"},
                    requiredMode = Schema.RequiredMode.REQUIRED) String role) {}
    @Schema(name = "LoginResponse", description = "로그인 성공 응답")
    record LoginResponse(String accessToken, MemberResponse member) {
        @Override
        public String toString() { return "LoginResponse[redacted]"; }
    }
    static class LoginFailedException extends RuntimeException {}
}
