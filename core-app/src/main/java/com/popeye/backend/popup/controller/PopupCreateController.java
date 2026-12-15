package com.popeye.backend.popup.controller;

import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import com.popeye.web.ApiController;
import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.popup.dto.PopupCreateRequest;
import com.popeye.backend.popup.dto.PopupCreateResponse;
import com.popeye.backend.popup.domain.PopupCreationInProgress;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.service.PopupCreateService;
import com.popeye.backend.popup.service.PopupCreateValidation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.JsonNode;

@ApiController
public class PopupCreateController {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PopupCreateService service;
    public PopupCreateController(PopupCreateService service) { this.service = service; }

    @PostMapping(value = "/host/popups", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createPopup", summary = "API-15 팝업 등록",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", format = "uuid")),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = PopupCreateRequest.class))))
    @ApiResponse(responseCode = "201", description = "신규 팝업 등록", content = @Content(schema = @Schema(implementation = PopupCreateResponse.class)))
    @ApiResponse(responseCode = "200", description = "완료된 동일 요청 재전송. 최초 생성 시각을 보존합니다.",
            content = @Content(schema = @Schema(implementation = PopupCreateResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED")
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED")
    @ApiResponse(responseCode = "409", description = "IDEMPOTENCY_KEY_REUSED: 같은 키의 다른 내용, "
            + "REQUEST_IN_PROGRESS: 같은 회원·키의 제출 처리 중. 변경 요청을 반복하지 않고 API-16으로 결과 확인",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "503", description = "일시적 DB 실패. 빈 본문, Retry-After: 1", content = @Content)
    ResponseEntity<?> create(@AuthenticationPrincipal MemberPrincipal member,
            @RequestBody(required = false) JsonNode body, HttpServletRequest http) {
        var headers = Collections.list(http.getHeaders("Idempotency-Key"));
        UUID key;
        try {
            if (headers.size() != 1) throw new IllegalArgumentException();
            String value = headers.getFirst();
            key = UUID.fromString(value);
            if (!key.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            throw new PopupCreateValidation.Invalid(List.of(new FieldError("Idempotency-Key", "UUID 하나가 필요해요.")));
        }
        var request = PopupCreateValidation.parse(body);
        var result = service.create(member.memberId(), key, request);
        return ResponseEntity.status(result.created() ? 201 : 200).cacheControl(CacheControl.noStore())
                .body(PopupCreateResponse.of(result.popupId(),
                        result.createdAt().atZone(SEOUL).toOffsetDateTime()));
    }

    @ExceptionHandler(PopupCreateValidation.Invalid.class)
    ResponseEntity<PopupValidationError> invalid(PopupCreateValidation.Invalid exception) {
        return error(400, "VALIDATION_FAILED", exception.getMessage(), exception.errors());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<PopupValidationError> malformed() {
        return error(400, "VALIDATION_FAILED", "JSON 객체를 확인해주세요.", List.of());
    }

    @ExceptionHandler(PopupCreateService.Conflict.class)
    ResponseEntity<PopupValidationError> conflict() {
        return error(409, "IDEMPOTENCY_KEY_REUSED", "같은 키로 다른 요청을 등록할 수 없어요.", List.of());
    }

    @ExceptionHandler(PopupCreationInProgress.class)
    ResponseEntity<PopupValidationError> inProgress() {
        return error(409, "REQUEST_IN_PROGRESS", "등록을 처리하고 있어요. 관리 중인 팝업 목록에서 결과를 확인해 주세요.", List.of());
    }

    @ExceptionHandler(PopupCreateService.UnknownOwner.class)
    ResponseEntity<PopupValidationError> unknownOwner() {
        return ResponseEntity.status(401).header("WWW-Authenticate", "Bearer").cacheControl(CacheControl.noStore())
                .body(new PopupValidationError("UNAUTHORIZED", "로그인이 필요하거나 인증 정보가 유효하지 않습니다.", List.of()));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(503).header("Retry-After", "1").cacheControl(CacheControl.noStore())
                .build();
    }

    private static ResponseEntity<PopupValidationError> error(int status, String code, String message, List<FieldError> fields) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new PopupValidationError(code, message, fields));
    }
}
