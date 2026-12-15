package com.popeye.backend.popup.controller;

import java.util.ArrayList;
import java.util.List;

import com.popeye.web.ApiController;
import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.popup.dto.HostPopupListResponse;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.service.HostPopupListService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@ApiController
@Tag(name = "팝업 관리", description = "로그인한 회원이 등록한 팝업을 관리하는 API")
public class HostPopupListController {

    private final HostPopupListService popupList;
    private final int maxSize;

    public HostPopupListController(HostPopupListService popupList,
            @Value("${popeye.popups.pagination.default-size}") int defaultSize,
            @Value("${popeye.popups.pagination.max-size}") int maxSize) {
        if (defaultSize < 1 || defaultSize > maxSize) {
            throw new IllegalArgumentException("popeye.popups.pagination requires 1 <= default-size <= max-size");
        }
        this.popupList = popupList;
        this.maxSize = maxSize;
    }

    @GetMapping(value = "/host/popups", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listHostPopups", summary = "API-16 관리하는 팝업 목록 조회",
            description = "JWT 회원 본인이 등록한 팝업을 생성 시각 내림차순, ID 내림차순으로 조회합니다. "
                    + "숨김·운영 종료 팝업을 포함하며 운영 종료 시각 이상이면 ENDED를 반환합니다. "
                    + "createdAt은 API-15와 동일한 초 단위 서울 시각이며 ownerId/memberId 쿼리는 조회 범위에 영향을 주지 않습니다.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
    @ApiResponse(responseCode = "200", description = "관리 목록. 조회 대상이 없거나 페이지를 넘기면 items는 빈 배열입니다.",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(example = "no-store")),
            content = @Content(schema = @Schema(implementation = HostPopupListResponse.class)))
    @ApiResponse(responseCode = "400", description = "페이지 또는 크기가 정수가 아니거나 허용 범위를 벗어났습니다.",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED: 유효한 Bearer JWT가 필요합니다.")
    @ApiResponse(responseCode = "503", description = "일시적인 DB 연결·처리 실패. 빈 본문을 반환합니다.",
            headers = {
                @Header(name = HttpHeaders.RETRY_AFTER, schema = @Schema(example = "1")),
                @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(example = "no-store"))
            }, content = @Content)
    ResponseEntity<?> listPopups(@AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "0 이상의 페이지 번호. 생략 시 기존 페이지 기본 설정을 사용합니다.",
                    schema = @Schema(type = "integer", format = "int32", minimum = "0"))
            @RequestParam(name = "page", defaultValue = "${popeye.popups.pagination.default-page}") String page,
            @Parameter(description = "페이지 크기. 1 이상이며 기본 최대값은 100입니다. 기존 페이지 설정을 사용합니다.",
                    schema = @Schema(type = "integer", format = "int32", minimum = "1"))
            @RequestParam(name = "size", defaultValue = "${popeye.popups.pagination.default-size}") String size) {
        List<FieldError> errors = new ArrayList<>();
        Integer pageNumber = parsePagination(page, "page", 0, Integer.MAX_VALUE, errors);
        Integer pageSize = parsePagination(size, "size", 1, maxSize, errors);
        if (!errors.isEmpty()) {
            return invalidPagination(errors);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(popupList.findPage(member.memberId(), pageNumber, pageSize));
    }

    private Integer parsePagination(String value, String field, int minimum, int maximum, List<FieldError> errors) {
        String normalized = value.trim();
        final int number;
        try {
            number = Integer.parseInt(normalized);
        } catch (NumberFormatException exception) {
            String reason = "정수를 입력해 주세요.";
            if (normalized.matches("[+-]?[0-9]+")) {
                reason = normalized.startsWith("-")
                        ? minimum + " 이상의 정수를 입력해 주세요."
                        : maximum + " 이하의 정수를 입력해 주세요.";
            }
            errors.add(new FieldError(field, reason));
            return null;
        }
        if (number < minimum) {
            errors.add(new FieldError(field, minimum + " 이상의 정수를 입력해 주세요."));
        } else if (number > maximum) {
            errors.add(new FieldError(field, maximum + " 이하의 정수를 입력해 주세요."));
        }
        return number;
    }

    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    ResponseEntity<Void> handleTemporaryDatabaseFailure() {
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, "1").build();
    }

    private ResponseEntity<PopupValidationError> invalidPagination(List<FieldError> errors) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PopupValidationError("VALIDATION_FAILED", "페이지 조회 조건을 확인해 주세요.",
                        errors));
    }
}
