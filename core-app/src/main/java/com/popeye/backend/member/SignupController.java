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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "회원 인증", description = "인증 없이 호출하는 회원가입·로그인 API")
class SignupController {
    private final SignupService signupService;

    SignupController(SignupService signupService) {
        this.signupService = signupService;
    }

    @PostMapping("/auth/signup")
    @Operation(operationId = "signup", summary = "API-01 회원가입",
            description = "계정을 생성하고 memberId만 반환합니다. 토큰은 발급하지 않습니다. "
                    + "반복·동시 요청은 이메일 UNIQUE 제약으로 중복을 방지하며, 이미 가입된 이메일은 409입니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "회원가입 성공",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = SignupResponse.class),
                        examples = @ExampleObject(value = "{\"memberId\":1}"))),
        @ApiResponse(responseCode = "400", description = "필수값·형식 오류. 확인 가능한 필드를 fieldErrors에 반환",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class),
                        examples = @ExampleObject(value = "{\"code\":\"VALIDATION_FAILED\",\"message\":\"회원가입 입력값이 올바르지 않습니다.\",\"fieldErrors\":[{\"field\":\"birthDate\",\"reason\":\"생년월일은 오늘보다 이전이어야 합니다.\"}]}"))),
        @ApiResponse(responseCode = "409", description = "이미 가입된 이메일",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class),
                        examples = @ExampleObject(value = "{\"code\":\"EMAIL_DUPLICATED\",\"message\":\"이미 가입된 이메일이에요.\",\"fieldErrors\":[]}")))
    })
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

    @Schema(name = "SignupResponse", description = "회원가입 성공 응답")
    record SignupResponse(@Schema(description = "생성된 회원 ID", example = "1") long memberId) {}
    @Schema(name = "SignupErrorResponse", description = "회원가입 오류. fieldErrors는 입력 오류일 때만 채웁니다.")
    record ErrorResponse(String code, String message, List<SignupValidation.FieldError> fieldErrors) {}
}
