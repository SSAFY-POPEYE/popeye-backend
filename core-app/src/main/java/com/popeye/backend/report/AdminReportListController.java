package com.popeye.backend.report;

import java.util.ArrayList;
import java.util.List;

import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.ApiErrorResponse;
import com.popeye.backend.common.ApiErrorResponse.FieldError;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.web.ApiController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@ApiController
class AdminReportListController {
    private final AdminReportAccess access;
    private final AdminReportListService reports;

    AdminReportListController(AdminReportAccess access, AdminReportListService reports) {
        this.access = access;
        this.reports = reports;
    }

    @GetMapping(value = "/admin/reports", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listAdminReports", summary = "API-19 관리자 리포트 목록 조회",
            description = "저장된 리포트를 생성 시각과 ID 내림차순으로 조회합니다. 분석 중인 리포트도 포함합니다.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
    @ApiResponse(responseCode = "200", description = "리포트 목록. 조회 결과가 없으면 items는 빈 배열입니다.",
            content = @Content(schema = @Schema(implementation = AdminReportListResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED: 페이지 또는 크기가 유효하지 않습니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED: 유효한 Bearer JWT가 필요합니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "403", description = "FORBIDDEN: 관리자 권한이 필요합니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "일시적인 데이터베이스 오류입니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    ResponseEntity<?> list(@AuthenticationPrincipal MemberPrincipal member,
            @Parameter(schema = @Schema(type = "integer", format = "int32", defaultValue = "0", minimum = "0"))
            @RequestParam(name = "page", required = false) String page,
            @Parameter(schema = @Schema(type = "integer", format = "int32", defaultValue = "20",
                    minimum = "1", maximum = "100"))
            @RequestParam(name = "size", required = false) String size) {
        if (!access.isAdmin(member.memberId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                    .body(AdminReportAccess.FORBIDDEN);
        }

        var errors = new ArrayList<FieldError>();
        int pageNumber = paginationValue(page, "page", 0, 0, Integer.MAX_VALUE, errors);
        int pageSize = paginationValue(size, "size", 20, 1, 100, errors);
        if (!errors.isEmpty()) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(new ApiErrorResponse("VALIDATION_FAILED", "페이지 조회 조건을 확인해 주세요.", errors));
        }

        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.findPage(pageNumber, pageSize));
    }

    private static int paginationValue(String raw, String field, int defaultValue, int min, int max,
            List<FieldError> errors) {
        if (raw == null) return defaultValue;
        try {
            int value = Integer.parseInt(raw.strip());
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {
            // Both non-integer and out-of-range inputs use the same field error.
        }
        errors.add(new FieldError(field, min + "에서 " + max + " 사이의 정수를 입력해 주세요."));
        return defaultValue;
    }

    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    ResponseEntity<ApiErrorResponse> databaseUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(new ApiErrorResponse("SERVICE_BUSY", "잠시 후 다시 시도해 주세요.", List.of()));
    }
}
