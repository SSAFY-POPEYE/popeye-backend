package com.popeye.backend.member;

import java.util.Objects;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

@Service
class SignupService {
    private final SignupValidation validation;
    private final PasswordHash passwordHash;
    private final JdbcClient jdbc;

    SignupService(SignupValidation validation, PasswordHash passwordHash, JdbcClient jdbc) {
        this.validation = validation;
        this.passwordHash = passwordHash;
        this.jdbc = jdbc;
    }

    public long signup(SignupRequest request) {
        var birthDate = validation.validate(request);
        String encodedPassword = passwordHash.encode(request.password());
        var keys = new GeneratedKeyHolder();
        try {
            // One INSERT is atomic in autocommit mode. Hashing needs no database connection.
            // The case-insensitive email UNIQUE constraint also protects concurrent requests.
            jdbc.sql("""
                    INSERT INTO users (email, password_hash, name, birth_date, gender, phone)
                    VALUES (:email, :passwordHash, :name, :birthDate, :gender, :phone)
                    """)
                    .param("email", request.email())
                    .param("passwordHash", encodedPassword)
                    .param("name", request.name())
                    .param("birthDate", birthDate)
                    .param("gender", request.gender())
                    .param("phone", request.phone())
                    .update(keys, "id");
        } catch (DuplicateKeyException exception) {
            throw new DuplicateEmailException();
        }
        return Objects.requireNonNull(keys.getKey(), "생성된 회원 ID가 없습니다.").longValue();
    }

    static class DuplicateEmailException extends RuntimeException {
        DuplicateEmailException() {
            super("이미 가입된 이메일이에요.");
        }
    }
}
