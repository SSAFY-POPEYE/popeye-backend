package com.popeye.backend.reservation;

import java.util.List;
import java.util.regex.Pattern;

import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.common.OpenApiConfig;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@Tag(name = "예약")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
class ReservationQueryController {

    private static final Pattern DECIMAL_ID = Pattern.compile("[0-9]+");
    private static final String INVALID_ID_MESSAGE = "예약 ID를 확인해 주세요.";
    private static final String INVALID_ID_REASON = "예약 ID는 1 이상 9223372036854775807 이하의 정수여야 해요.";
    private static final String NOT_FOUND_MESSAGE = "찾을 수 없는 예약이에요.";
    private static final String INVALID_ID_EXAMPLE = "{\"code\":\"VALIDATION_FAILED\",\"message\":\""
            + INVALID_ID_MESSAGE + "\",\"fieldErrors\":[{\"field\":\"reservationId\",\"reason\":\""
            + INVALID_ID_REASON + "\"}]}";
    private static final String NOT_FOUND_EXAMPLE = "{\"code\":\"RESERVATION_NOT_FOUND\",\"message\":\""
            + NOT_FOUND_MESSAGE + "\",\"fieldErrors\":[]}";
    private static final String UNAUTHORIZED_EXAMPLE = "{\"code\":\"UNAUTHORIZED\","
            + "\"message\":\"로그인이 필요하거나 인증 정보가 유효하지 않습니다.\",\"fieldErrors\":[]}";

    private static final String RESERVATION_EXAMPLE = """
            {
              "reservationId": "42030", "reservationNumber": "PE-TEST-42030",
              "popup": {"popupId": "42010", "name": "POP-EYE 체험 팝업",
                        "location": "서울 성동구", "maxCompanions": 1},
              "timeSlot": {"slotId": "42020", "startsAt": "2030-06-02T13:00:00+09:00",
                           "endsAt": "2030-06-02T14:00:00+09:00"},
              "createdAt": "2030-06-01T14:00:40+09:00"
            }
            """;
    private static final String DETAIL_EXAMPLE =
            "{\"code\":\"RESERVATION_DETAIL\",\"data\":" + RESERVATION_EXAMPLE + "}";

    private static final String DEFAULT_SIZE = "20";
    private static final int MAX_SIZE = 100;
    private static final String LIST_EXAMPLE =
            "{\"code\":\"" + MemberReservationListResponse.CODE + "\",\"data\":{\"items\":[" + RESERVATION_EXAMPLE + """
            ], "page": 0, "size": 20, "totalElements": 1, "totalPages": 1, "hasNext": false}}
            """;
    private static final String EMPTY_LIST_EXAMPLE =
            "{\"code\":\"" + MemberReservationListResponse.CODE + "\",\"data\":" + """
            {"items":[],"page":0,"size":20,
              "totalElements":0,"totalPages":0,"hasNext":false}}
            """;
    private static final String INVALID_PAGE_EXAMPLE = """
            {"code":"VALIDATION_FAILED","message":"페이지 조회 조건을 확인해 주세요.",
              "fieldErrors":[{"field":"page","reason":"0 이상의 정수를 입력해 주세요."}]}
            """;

    private final ReservationQueryService reservations;

    ReservationQueryController(ReservationQueryService reservations) {
        this.reservations = reservations;
    }

    @GetMapping(value = "/reservations/{reservationId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getReservationDetail", summary = "API-13 예약 상세 조회",
            description = "로그인한 회원 본인의 확정 예약을 조회합니다. 입장 토큰은 필요하지 않아 예약 제한 시간이 "
                    + "끝난 뒤에도 조회할 수 있습니다. 다른 회원의 예약과 없는 예약은 같은 404로 응답합니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "예약 상세 조회 성공",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = ReservationDetailResponse.class),
                        examples = @ExampleObject(value = DETAIL_EXAMPLE))),
        @ApiResponse(responseCode = "400", description = "예약 ID 형식 또는 범위 오류",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = INVALID_ID_EXAMPLE))),
        @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 액세스 토큰이 유효하지 않음",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE))),
        @ApiResponse(responseCode = "404", description = "예약이 없거나 본인의 예약이 아님",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    })
    ResponseEntity<?> getReservationDetail(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "양의 정수를 나타내는 예약 ID 문자열", example = "42030")
            @PathVariable String reservationId) {
        long id;
        try {
            id = DECIMAL_ID.matcher(reservationId).matches() ? Long.parseLong(reservationId) : 0;
        } catch (NumberFormatException exception) {
            return invalidId();
        }
        if (id < 1) {
            return invalidId();
        }

        var detail = reservations.findDetail(id, member.memberId());
        if (detail.isEmpty()) {
            return error(HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", NOT_FOUND_MESSAGE, List.of());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail.get());
    }

    @GetMapping(value = "/members/me/reservations", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listMyReservations", summary = "API-14 내 예약 목록 조회",
            description = "본인의 확정 예약을 확정 시각 내림차순으로 조회합니다. 확정 시각이 같으면 예약 ID 내림차순입니다. "
                    + "예약이 없거나 마지막 페이지를 넘기면 items가 빈 배열입니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "내 예약 목록 조회 성공",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = MemberReservationListResponse.class),
                        examples = {
                            @ExampleObject(name = "normalPage", summary = "예약이 있는 페이지", value = LIST_EXAMPLE),
                            @ExampleObject(name = "emptyPage", summary = "예약이 없는 첫 페이지", value = EMPTY_LIST_EXAMPLE)
                        })),
        @ApiResponse(responseCode = "400", description = "페이지 또는 크기 입력 오류",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = INVALID_PAGE_EXAMPLE))),
        @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 액세스 토큰이 유효하지 않음",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    })
    ResponseEntity<?> listMyReservations(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "0부터 시작하는 페이지 번호", schema = @Schema(minimum = "0"))
            @RequestParam(name = "page", defaultValue = "0") int page,
            @Parameter(description = "페이지당 예약 수", schema = @Schema(minimum = "1", maximum = "100"))
            @RequestParam(name = "size", defaultValue = DEFAULT_SIZE) int size) {
        if (page < 0) {
            return invalidPagination("page", "0 이상의 정수를 입력해 주세요.");
        }
        if (size < 1) {
            return invalidPagination("size", "1 이상의 정수를 입력해 주세요.");
        }
        if (size > MAX_SIZE) {
            return invalidPagination("size", MAX_SIZE + " 이하의 정수를 입력해 주세요.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(reservations.findPage(member.memberId(), page, size));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<PopupValidationError> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return invalidPagination(exception.getName(), "정수를 입력해 주세요.");
    }

    private ResponseEntity<PopupValidationError> invalidPagination(String field, String reason) {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "페이지 조회 조건을 확인해 주세요.",
                List.of(new FieldError(field, reason)));
    }

    private ResponseEntity<PopupValidationError> invalidId() {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", INVALID_ID_MESSAGE,
                List.of(new FieldError("reservationId", INVALID_ID_REASON)));
    }

    private static ResponseEntity<PopupValidationError> error(HttpStatus status, String code, String message,
                                                       List<FieldError> fields) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(new PopupValidationError(code, message, fields));
    }
}
