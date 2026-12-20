package com.popeye.backend.report;

import java.io.IOException;
import java.time.Clock;
import java.util.Collections;
import java.util.List;

import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.ApiErrorResponse;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.report.AdminReportListResponse.AiStatus;
import com.popeye.web.ApiController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@ApiController
class AdminReportCreateController {
    static final String CREATED_REPORT_ID = AdminReportCreateController.class.getName() + ".createdReportId";

    private final AdminReportAccess access;
    private final AdminReportStore reports;
    private final AdminReportMetrics metrics;
    private final Clock clock;

    AdminReportCreateController(AdminReportAccess access, AdminReportStore reports, AdminReportMetrics metrics,
            @Qualifier("applicationClock") Clock clock) {
        this.access = access;
        this.reports = reports;
        this.metrics = metrics;
        this.clock = clock;
    }

    @PostMapping(value = "/admin/reports", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createAdminReport", summary = "API-20 관리자 리포트 생성",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", format = "uuid")),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = ReportInput.class))))
    @ApiResponse(responseCode = "201", description = "최초 생성. 초기 AI 상태는 ANALYZING입니다.",
            content = @Content(schema = @Schema(implementation = AdminReportCreateResponse.class)))
    @ApiResponse(responseCode = "200", description = "이미 생성된 리포트와 현재 AI 상태.",
            content = @Content(schema = @Schema(implementation = AdminReportCreateResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED")
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED")
    @ApiResponse(responseCode = "403", description = "FORBIDDEN")
    @ApiResponse(responseCode = "409", description = "IDEMPOTENCY_KEY_REUSED 또는 REQUEST_IN_PROGRESS")
    @ApiResponse(responseCode = "422", description = "REPORT_NO_METRICS")
    @ApiResponse(responseCode = "502", description = "METRICS_UNAVAILABLE")
    ResponseEntity<?> create(@AuthenticationPrincipal MemberPrincipal member, HttpServletRequest http,
            @RequestBody(required = false) byte[] body) {
        long adminId = member.memberId();
        if (!access.isAdmin(adminId)) return response(403, AdminReportAccess.FORBIDDEN);

        AdminReportCreateRequest request = AdminReportCreateRequest.parse(
                Collections.list(http.getHeaders("Idempotency-Key")), body, clock.instant());
        return switch (reports.claim(adminId, request)) {
            case AdminReportStore.Replay replay ->
                    response(200, AdminReportCreateResponse.of(replay.reportId(), replay.status()));
            case AdminReportStore.Conflict.REUSED ->
                    error(409, "IDEMPOTENCY_KEY_REUSED", "같은 키로 다른 요청을 보낼 수 없어요.");
            case AdminReportStore.Conflict.IN_PROGRESS -> inProgress();
            case AdminReportStore.Claimed claim -> createClaimed(http, adminId, request, claim.token());
        };
    }

    private ResponseEntity<?> createClaimed(HttpServletRequest http, long adminId,
            AdminReportCreateRequest request, String token) {
        try {
            var table = metrics.collect(request.from(), request.to());
            if (table.rows().isEmpty()) {
                reports.release(adminId, request.key(), token);
                return error(422, "REPORT_NO_METRICS", "이 구간에는 기록이 없어요");
            }
            var report = reports.create(adminId, request, token, AdminReportHttp.JSON.writeValueAsString(table));
            if (report.isEmpty()) return inProgress();
            long reportId = report.get();
            http.setAttribute(CREATED_REPORT_ID, reportId);
            return response(201, AdminReportCreateResponse.of(reportId, AiStatus.ANALYZING));
        } catch (IOException exception) {
            reports.release(adminId, request.key(), token);
            return error(502, "METRICS_UNAVAILABLE", "지표를 불러오지 못했어요");
        }
    }

    @ExceptionHandler(AdminReportCreateRequest.Invalid.class)
    ResponseEntity<?> invalid(AdminReportCreateRequest.Invalid failure) {
        return response(400, new ApiErrorResponse("VALIDATION_FAILED", "리포트 생성 조건을 확인해 주세요.", failure.errors));
    }

    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    ResponseEntity<ApiErrorResponse> databaseUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(new ApiErrorResponse("SERVICE_BUSY", "잠시 후 다시 시도해 주세요.", List.of()));
    }

    private static ResponseEntity<?> inProgress() {
        return error(409, "REQUEST_IN_PROGRESS", "리포트를 만들고 있어요.");
    }

    private static ResponseEntity<?> error(int status, String code, String message) {
        return response(status, new ApiErrorResponse(code, message, List.of()));
    }

    private static <T> ResponseEntity<T> response(int status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }

    record ReportInput(@Schema(format = "date-time", requiredMode = Schema.RequiredMode.REQUIRED) String from,
                       @Schema(format = "date-time", requiredMode = Schema.RequiredMode.REQUIRED) String to,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String memo) {}
}
