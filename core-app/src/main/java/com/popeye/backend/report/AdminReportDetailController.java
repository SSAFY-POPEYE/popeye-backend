package com.popeye.backend.report;

import java.util.List;
import java.util.regex.Pattern;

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
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@ApiController
class AdminReportDetailController {
    private static final Pattern DECIMAL_ID = Pattern.compile("[0-9]+");

    private final AdminReportAccess access;
    private final AdminReportDetailService reports;

    AdminReportDetailController(AdminReportAccess access, AdminReportDetailService reports) {
        this.access = access;
        this.reports = reports;
    }

    @GetMapping(value = "/admin/reports/{reportId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getAdminReportDetail", summary = "API-21 관리자 리포트 상세 조회",
            description = "저장된 지표와 AI 상태를 읽습니다. AI 해석은 완료된 상태에서만 제공합니다.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
    @ApiResponse(responseCode = "200", description = "리포트 상세",
            content = @Content(schema = @Schema(implementation = AdminReportDetailResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED: 리포트 ID 형식 또는 범위 오류",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED: 유효한 Bearer JWT가 필요합니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "403", description = "FORBIDDEN: 관리자 권한이 필요합니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "404", description = "REPORT_NOT_FOUND: 리포트가 존재하지 않습니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "SERVICE_BUSY: 일시적인 데이터베이스 오류입니다.",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    ResponseEntity<?> get(@AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "양의 64비트 정수를 나타내는 리포트 ID 문자열", example = "7001")
            @PathVariable("reportId") String reportId) {
        if (!access.isAdmin(member.memberId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                    .body(AdminReportAccess.FORBIDDEN);
        }

        long id;
        try {
            id = DECIMAL_ID.matcher(reportId).matches() ? Long.parseLong(reportId) : 0;
        } catch (NumberFormatException exception) {
            return invalidId();
        }
        if (id < 1) return invalidId();

        var report = reports.find(id);
        if (report.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore())
                    .body(new ApiErrorResponse("REPORT_NOT_FOUND", "찾을 수 없는 리포트예요", List.of()));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(report.get());
    }

    private static ResponseEntity<ApiErrorResponse> invalidId() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(new ApiErrorResponse("VALIDATION_FAILED", "리포트 ID를 확인해 주세요.",
                        List.of(new FieldError("reportId", "리포트 ID는 1 이상 9223372036854775807 이하의 정수여야 해요."))));
    }

    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class})
    ResponseEntity<ApiErrorResponse> databaseUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(new ApiErrorResponse("SERVICE_BUSY", "잠시 후 다시 시도해 주세요.", List.of()));
    }
}
