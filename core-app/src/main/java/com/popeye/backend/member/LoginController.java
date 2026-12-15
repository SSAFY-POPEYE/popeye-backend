package com.popeye.backend.member;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;

import com.popeye.web.ApiController;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.exc.MismatchedInputException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

@ApiController
@Tag(name = "회원 인증", description = "인증 없이 호출하는 회원가입·로그인 API")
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
    @Operation(operationId = "login", summary = "API-02 로그인",
            description = "이메일과 bcrypt cost 10 비밀번호를 확인하고 RS256 JWT를 발급합니다. "
                    + "LOGIN_COMPLETED와 data 안에 토큰·Bearer·실제 유효 초·회원 정보를 반환합니다. 회원 ID는 문자열입니다. "
                    + "성공한 반복 요청은 매번 새 토큰을 받습니다. "
                    + "인스턴스별 처리 한도를 넘으면 대기 없이 503을 반환합니다. "
                    + "실제 JWT 유효기간과 운영 처리 한도는 미정이며 외부 설정으로 공급합니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "로그인 성공",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = LoginResponse.class),
                        examples = @ExampleObject(value = """
                                {"code":"LOGIN_COMPLETED","data":{"accessToken":"<RS256 JWT>","tokenType":"Bearer",
                                "expiresInSeconds":120,"member":{"memberId":"1","name":"가입회원","role":"USER"}}}
                                """))),
        @ApiResponse(responseCode = "400", description = "필수값·형식·JSON 타입 오류. 식별 가능한 필드를 fieldErrors에 반환",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class),
                        examples = @ExampleObject(value = "{\"code\":\"VALIDATION_FAILED\",\"message\":\"로그인 입력값을 확인해 주세요.\",\"fieldErrors\":[{\"field\":\"password\",\"reason\":\"비밀번호를 입력해 주세요.\"}]}"))),
        @ApiResponse(responseCode = "401", description = "미등록 이메일·비밀번호 불일치를 구분하지 않는 인증 실패",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class),
                        examples = @ExampleObject(value = "{\"code\":\"LOGIN_FAILED\",\"message\":\"이메일 또는 비밀번호가 맞지 않아요\",\"fieldErrors\":[]}"))),
        @ApiResponse(responseCode = "503", description = "동시 로그인 처리 한도 초과. 빈 본문, Retry-After 생략. 기존 공통 규칙으로 재시도",
                content = @Content)
    })
    ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        if (!slots.tryAcquire()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(LoginResponse.from(service.login(request)));
        } finally {
            slots.release();
        }
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalidInput(MethodArgumentNotValidException exception) {
        var errors = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldError(error.getField(), error.getDefaultMessage()))
                .sorted(Comparator.comparing(FieldError::field)).toList();
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(new ErrorResponse(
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
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(new ErrorResponse(
                "VALIDATION_FAILED", "로그인 입력값을 확인해 주세요.", errors));
    }

    @ExceptionHandler(LoginService.LoginFailedException.class)
    ResponseEntity<ErrorResponse> loginFailed() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore()).body(new ErrorResponse(
                "LOGIN_FAILED", "이메일 또는 비밀번호가 맞지 않아요", List.of()));
    }

    record FieldError(String field, String reason) {}
    @Schema(name = "LoginErrorResponse", description = "로그인 오류. 인증 실패의 fieldErrors는 빈 배열입니다.")
    record ErrorResponse(String code, String message, List<FieldError> fieldErrors) {}
}
