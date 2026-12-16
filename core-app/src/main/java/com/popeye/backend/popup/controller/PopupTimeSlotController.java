package com.popeye.backend.popup.controller;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

import com.popeye.web.ApiController;
import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.popup.dto.PopupTimeSlotsResponse;
import com.popeye.backend.popup.dto.PopupTimeSlotsResponse.Status;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.service.PopupTimeSlotService;
import com.popeye.backend.reservation.EntryAccessVerifier;
import com.popeye.backend.reservation.QueueReservationClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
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
class PopupTimeSlotController {

    private static final String ENTRY_TOKEN = "X-Entry-Token";

    private final PopupTimeSlotService timeSlots;
    private final ObjectProvider<EntryAccessVerifier> entryAccess;
    private final Clock clock;

    PopupTimeSlotController(PopupTimeSlotService timeSlots, ObjectProvider<EntryAccessVerifier> entryAccess,
                            @Qualifier("applicationClock") Clock clock) {
        this.timeSlots = timeSlots;
        this.entryAccess = entryAccess;
        this.clock = clock;
    }

    @GetMapping(value = "/popups/{popupId}/time-slots", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getPopupTimeSlots", summary = "API-11 시간대와 남은 자리 조회",
            description = "입장한 회원의 회차별 잔여 예약 건수를 조회합니다. 응답은 캐시하지 않습니다.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
            parameters = @Parameter(name = ENTRY_TOKEN, in = ParameterIn.HEADER, required = true,
                    description = "해당 팝업의 본인 입장 토큰", schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "200", description = "조회 성공",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(type = "string", example = "no-store")),
            content = @Content(schema = @Schema(implementation = PopupTimeSlotsResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED",
            headers = @Header(name = HttpHeaders.WWW_AUTHENTICATE, schema = @Schema(type = "string", example = "Bearer")),
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "403", description = "NOT_ENTERED 또는 ENTRY_EXPIRED",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "404", description = "POPUP_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "409", description = "POPUP_SOLD_OUT",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "501", description = "NOT_IMPLEMENTED — 입장 토큰 검증 연동 전",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "503", description = "SERVICE_BUSY — 대기열 장애",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    ResponseEntity<?> getPopupTimeSlots(@PathVariable String popupId,
                                        @AuthenticationPrincipal MemberPrincipal member,
                                        HttpServletRequest request) {
        long id = positiveId(popupId);
        if (id == 0) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(new PopupValidationError("VALIDATION_FAILED", "팝업 ID를 확인해 주세요.",
                            List.of(new FieldError("popupId", "팝업 ID는 양의 정수여야 해요."))));
        }

        var tokens = Collections.list(request.getHeaders(ENTRY_TOKEN));
        if (tokens.size() != 1 || tokens.getFirst().isBlank() || tokens.getFirst().contains(",")) {
            return error(HttpStatus.FORBIDDEN, "NOT_ENTERED", "해당 팝업에 입장해 주세요.");
        }
        var verifier = entryAccess.getIfAvailable();
        if (verifier == null) {
            return error(HttpStatus.NOT_IMPLEMENTED, "NOT_IMPLEMENTED", "아직 예약 시간대를 조회할 수 없어요.");
        }

        var observedAt = clock.instant();
        return switch (verifier.verify(member.memberId(), id, tokens.getFirst(), observedAt)) {
            case EntryAccessVerifier.Rejection.NOT_ENTERED -> error(HttpStatus.FORBIDDEN, "NOT_ENTERED", "해당 팝업에 입장해 주세요.");
            case EntryAccessVerifier.Rejection.ENTRY_EXPIRED -> error(HttpStatus.FORBIDDEN, "ENTRY_EXPIRED", "예약 가능 시간이 지났어요.");
            case EntryAccessVerifier.Granted ignored -> findTimeSlots(id, observedAt);
        };
    }

    @ExceptionHandler(QueueReservationClient.Failure.class)
    ResponseEntity<PopupValidationError> queueFailure(QueueReservationClient.Failure failure) {
        return failure.response();
    }

    private ResponseEntity<?> findTimeSlots(long popupId, Instant observedAt) {
        var result = timeSlots.findBookableSlots(popupId, observedAt);
        if (result.isEmpty()) {
            return error(HttpStatus.NOT_FOUND, "POPUP_NOT_FOUND", "찾을 수 없는 팝업이에요.");
        }
        var data = result.get();
        if (data.timeSlots().stream().noneMatch(slot -> slot.status() == Status.AVAILABLE)) {
            return error(HttpStatus.CONFLICT, "POPUP_SOLD_OUT", "예약할 수 있는 시간대가 없어요.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new PopupTimeSlotsResponse("TIME_SLOT_LIST", data));
    }

    private static long positiveId(String value) {
        try {
            return value.matches("[0-9]+") ? Long.parseLong(value) : 0;
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    private static ResponseEntity<PopupValidationError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new PopupValidationError(code, message, List.of()));
    }
}
