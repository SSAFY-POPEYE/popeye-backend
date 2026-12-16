package com.popeye.backend.reservation;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import com.popeye.web.ApiController;
import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.reservation.ReservationService.Command;
import com.popeye.backend.reservation.ReservationService.Failure;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.JsonNode;

@ApiController
class ReservationController {

    private static final String ENTRY_TOKEN = "X-Entry-Token";
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final ReservationService reservations;
    private final Clock clock;

    ReservationController(ReservationService reservations, @Qualifier("applicationClock") Clock clock) {
        this.reservations = reservations;
        this.clock = clock;
    }

    @PostMapping(value = "/popups/{popupId}/reservations", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "confirmReservation", summary = "API-12 예약 확정",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
            parameters = {
                @Parameter(name = ENTRY_TOKEN, in = ParameterIn.HEADER, required = true),
                @Parameter(name = IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true,
                        schema = @Schema(type = "string", format = "uuid"))
            },
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = RequestBodySchema.class))))
    @ApiResponse(responseCode = "201", description = "예약 최초 확정",
            content = @Content(schema = @Schema(implementation = ReservationResponse.class)))
    @ApiResponse(responseCode = "200", description = "이미 확정된 예약",
            content = @Content(schema = @Schema(implementation = ReservationResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "401", description = "UNAUTHORIZED",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "403", description = "NOT_ENTERED 또는 ENTRY_EXPIRED",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "404", description = "POPUP_NOT_FOUND 또는 TIME_SLOT_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "409", description = "ENTRY_NOT_STARTED, REQUEST_IN_PROGRESS, SLOT_SOLD_OUT, POPUP_SOLD_OUT 또는 IDEMPOTENCY_KEY_REUSED",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "501", description = "NOT_IMPLEMENTED — 입장 검증 연동 전",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    @ApiResponse(responseCode = "503", description = "SERVICE_BUSY — 대기열 장애 또는 일시적인 DB 잠금 충돌",
            content = @Content(schema = @Schema(implementation = PopupValidationError.class)))
    ResponseEntity<?> reserve(@PathVariable String popupId, @AuthenticationPrincipal MemberPrincipal member,
                              @RequestBody(required = false) JsonNode body, HttpServletRequest request) {
        var receivedAt = clock.instant();
        long popup = positiveId(popupId);
        if (popup == 0) {
            return invalid("popupId", "팝업 ID는 양의 정수 문자열이어야 해요.");
        }

        var slotNode = body == null ? null : body.get("slotId");
        long slot = slotNode == null || !slotNode.isString() ? 0 : positiveId(slotNode.asString());
        if (slot == 0) {
            return invalid("slotId", "회차 ID는 양의 정수 문자열이어야 해요.");
        }
        if (body.size() != 1) {
            return invalid("body", "요청에는 slotId만 보낼 수 있어요.");
        }

        var key = parseKey(singleHeader(request, IDEMPOTENCY_KEY));
        if (key == null) {
            return invalid(IDEMPOTENCY_KEY, "중복 방지 키는 UUID 하나여야 해요.");
        }
        var token = singleHeader(request, ENTRY_TOKEN);
        if (token == null) {
            throw Failure.notEntered();
        }

        var outcome = reservations.reserve(new Command(member.memberId(), popup, slot, key, receivedAt), token);
        var booking = outcome.booking();
        var data = new ReservationResponse.Data(Long.toString(booking.id()), booking.number(),
                Long.toString(booking.popupId()), Long.toString(booking.slotId()),
                booking.createdAt().atZone(SEOUL).toOffsetDateTime());
        return ResponseEntity.status(outcome.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(new ReservationResponse("RESERVATION_CONFIRMED", data));
    }

    @ExceptionHandler(QueueReservationClient.Failure.class)
    ResponseEntity<PopupValidationError> queueFailure(QueueReservationClient.Failure failure) {
        return failure.response();
    }

    @ExceptionHandler(Failure.class)
    ResponseEntity<PopupValidationError> reservationFailure(Failure failure) {
        return error(failure.status(), failure.code(), failure.getMessage(), List.of());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<PopupValidationError> malformedBody() {
        return invalid("body", "JSON 요청 본문을 확인해 주세요.");
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    ResponseEntity<PopupValidationError> bookingBusy() {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_BUSY", "잠시 후 같은 키로 다시 시도해 주세요.", List.of());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<PopupValidationError> databaseFailure() {
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "예약을 처리하지 못했어요.", List.of());
    }

    private static ResponseEntity<PopupValidationError> invalid(String field, String reason) {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "예약 입력값을 확인해 주세요.",
                List.of(new FieldError(field, reason)));
    }

    private static ResponseEntity<PopupValidationError> error(HttpStatus status, String code, String message,
                                                              List<FieldError> fields) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new PopupValidationError(code, message, fields));
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        var headers = Collections.list(request.getHeaders(name));
        if (headers.size() != 1 || headers.getFirst().isBlank() || headers.getFirst().contains(",")) {
            return null;
        }
        return headers.getFirst();
    }

    private static UUID parseKey(String value) {
        if (value == null || value.length() != 36) {
            return null;
        }
        try {
            UUID key = UUID.fromString(value);
            return key.toString().equalsIgnoreCase(value) ? key : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static long positiveId(String value) {
        try {
            return value.matches("[0-9]+") ? Long.parseLong(value) : 0;
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    record RequestBodySchema(@Schema(example = "701", requiredMode = Schema.RequiredMode.REQUIRED) String slotId) {}
}
