package com.popeye.backend.member;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

@Component
class SignupValidation {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final Validator validator;
    private final Clock clock;

    SignupValidation(Validator validator, Clock clock) {
        this.validator = validator;
        this.clock = clock;
    }

    LocalDate validate(SignupRequest request) {
        var errors = new ArrayList<FieldError>();
        validator.validate(request).forEach(violation -> errors.add(
                new FieldError(violation.getPropertyPath().toString(), violation.getMessage())));
        LocalDate birthDate = null;
        try {
            if (request.birthDate() == null || !request.birthDate().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new DateTimeParseException("Invalid birth date", "", 0);
            }
            birthDate = LocalDate.parse(request.birthDate());
            if (!birthDate.isBefore(LocalDate.now(clock.withZone(SEOUL)))) {
                errors.add(new FieldError("birthDate", "생년월일은 오늘보다 이전이어야 합니다."));
            }
        } catch (DateTimeParseException exception) {
            errors.add(new FieldError("birthDate", "생년월일을 YYYY-MM-DD 형식의 올바른 날짜로 입력해 주세요."));
        }
        if (!errors.isEmpty()) {
            errors.sort(Comparator.comparing(FieldError::field).thenComparing(FieldError::reason));
            throw new InvalidSignupException(errors);
        }
        return birthDate;
    }

    record FieldError(String field, String reason) {}

    static class InvalidSignupException extends RuntimeException {
        private final List<FieldError> fieldErrors;

        InvalidSignupException(List<FieldError> fieldErrors) {
            super("회원가입 입력값이 올바르지 않습니다.");
            this.fieldErrors = List.copyOf(fieldErrors);
        }

        List<FieldError> fieldErrors() {
            return fieldErrors;
        }
    }
}
