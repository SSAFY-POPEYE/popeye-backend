package com.popeye.backend.member;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.exc.MismatchedInputException;

@RestController
class SignupController {
    private final SignupService signupService;

    SignupController(SignupService signupService) {
        this.signupService = signupService;
    }

    @PostMapping("/auth/signup")
    ResponseEntity<SignupResponse> signup(@RequestBody SignupRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(new SignupResponse(signupService.signup(request)));
    }

    @ExceptionHandler(SignupValidation.InvalidSignupException.class)
    ResponseEntity<ErrorResponse> invalidInput(SignupValidation.InvalidSignupException exception) {
        return ResponseEntity.badRequest().body(new ErrorResponse(
                "VALIDATION_FAILED", exception.getMessage(), exception.fieldErrors()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> invalidBody(HttpMessageNotReadableException exception) {
        List<SignupValidation.FieldError> fieldErrors = List.of();
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof MismatchedInputException mismatch) {
                String field = mismatch.getPath().stream()
                        .map(reference -> reference.getPropertyName())
                        .filter(Objects::nonNull)
                        .collect(Collectors.joining("."));
                if (!field.isEmpty()) {
                    fieldErrors = List.of(new SignupValidation.FieldError(
                            field, "문자열을 입력해 주세요."));
                }
                break;
            }
        }
        return ResponseEntity.badRequest().body(new ErrorResponse(
                "VALIDATION_FAILED", "JSON 요청 본문과 각 필드의 형식을 확인해 주세요.", fieldErrors));
    }

    @ExceptionHandler(SignupService.DuplicateEmailException.class)
    ResponseEntity<ErrorResponse> duplicateEmail(SignupService.DuplicateEmailException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(
                "EMAIL_DUPLICATED", exception.getMessage(), List.of()));
    }

    record SignupResponse(long memberId) {}
    record ErrorResponse(String code, String message, List<SignupValidation.FieldError> fieldErrors) {}
}
