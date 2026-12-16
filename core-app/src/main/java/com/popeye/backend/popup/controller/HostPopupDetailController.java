package com.popeye.backend.popup.controller;

import java.util.List;
import java.util.regex.Pattern;

import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.popup.dto.HostPopupDetailResponse;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.service.HostPopupDetailService;
import com.popeye.web.ApiController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@ApiController
@Tag(name = "팝업 관리", description = "로그인한 회원이 등록한 팝업을 관리하는 API")
public class HostPopupDetailController {

    private static final Pattern DECIMAL_ID = Pattern.compile("[0-9]+");
    private static final String INVALID_ID_REASON = "팝업 ID는 1 이상 9223372036854775807 이하의 정수여야 해요.";

    private final HostPopupDetailService popupDetail;

    public HostPopupDetailController(HostPopupDetailService popupDetail) {
        this.popupDetail = popupDetail;
    }

    @GetMapping(value = "/host/popups/{popupId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getHostPopupDetail", summary = "API-17 관리하는 팝업 상세 조회",
            description = "JWT 회원 본인이 등록한 팝업의 정보와 전체 시간대의 등록 정원을 조회합니다. "
                    + "숨김·종료 팝업도 포함하며 상태는 API-16과 같습니다. "
                    + "타인 소유와 미존재는 동일한 404로 응답하고 조회는 데이터를 변경하지 않습니다.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
    @ApiResponse(responseCode = "200", description = "본인 등록 팝업 상세. 과거·매진 시간대도 시작 시각 순으로 포함합니다.",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(example = "no-store")),
            content = @Content(schema = @Schema(implementation = HostPopupDetailResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED: popupId 형식 또는 양의 64비트 정수 범위 오류",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(example = "no-store")),
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED: 유효한 Bearer JWT가 필요합니다. 경로 검증보다 우선합니다.",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "404", description = "POPUP_NOT_FOUND: 팝업이 없거나 본인이 등록하지 않음",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(example = "no-store")),
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    ResponseEntity<?> getDetail(@AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "1 이상 9223372036854775807 이하의 ASCII 십진 정수 ID 문자열", example = "501")
            @PathVariable String popupId) {
        final long id;
        try {
            id = DECIMAL_ID.matcher(popupId).matches() ? Long.parseLong(popupId) : 0;
        } catch (NumberFormatException exception) {
            return invalidId();
        }
        if (id < 1) {
            return invalidId();
        }
        var detail = popupDetail.findDetail(member.memberId(), id);
        if (detail.isEmpty()) {
            return error(404, "POPUP_NOT_FOUND", "찾을 수 없는 팝업이에요", List.of());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail.get());
    }

    private ResponseEntity<PopupValidationError> invalidId() {
        return error(400, "VALIDATION_FAILED", "팝업 ID를 확인해 주세요.",
                List.of(new FieldError("popupId", INVALID_ID_REASON)));
    }

    private ResponseEntity<PopupValidationError> error(int status, String code, String message, List<FieldError> fields) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(new PopupValidationError(code, message, fields));
    }
}
