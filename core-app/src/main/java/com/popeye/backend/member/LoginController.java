package com.popeye.backend.member;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;

import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.exc.MismatchedInputException;

@RestController
class LoginController {
    private final LoginService service;
    private final Semaphore slots;

    LoginController(LoginService service,
                    @Value("${popeye.auth.max-concurrent-logins}") int maxConcurrentLogins) {
        if (maxConcurrentLogins < 1) {
            throw new IllegalArgumentException("popeye.auth.max-concurrent-logins must be positive");
        }
        this.service = service;
        this.slots = new Semaphore(maxConcurrentLogins);
    }

    @PostMapping("/auth/login")
    ResponseEntity<LoginService.LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        if (!slots.tryAcquire()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        try {
            return ResponseEntity.ok(service.login(request));
        } finally {
            slots.release();
        }
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalidInput(MethodArgumentNotValidException exception) {
        var errors = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldError(error.getField(), error.getDefaultMessage()))
                .sorted(Comparator.comparing(FieldError::field)).toList();
        return ResponseEntity.badRequest().body(new ErrorResponse(
                "VALIDATION_FAILED", "로그인 입력값을 확인해 주세요.", errors));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> invalidBody(HttpMessageNotReadableException exception) {
        List<FieldError> errors = List.of();
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof MismatchedInputException mismatch) {
                String field = mismatch.getPath().stream().map(reference -> reference.getPropertyName())
                        .filter(Objects::nonNull).collect(Collectors.joining("."));
                if (!field.isEmpty()) errors = List.of(new FieldError(field, "문자열을 입력해 주세요."));
                break;
            }
        }
        return ResponseEntity.badRequest().body(new ErrorResponse(
                "VALIDATION_FAILED", "로그인 입력값을 확인해 주세요.", errors));
    }

    @ExceptionHandler(LoginService.LoginFailedException.class)
    ResponseEntity<ErrorResponse> loginFailed() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ErrorResponse(
                "LOGIN_FAILED", "이메일 또는 비밀번호가 맞지 않아요", List.of()));
    }

    record FieldError(String field, String reason) {}
    record ErrorResponse(String code, String message, List<FieldError> fieldErrors) {}
}
