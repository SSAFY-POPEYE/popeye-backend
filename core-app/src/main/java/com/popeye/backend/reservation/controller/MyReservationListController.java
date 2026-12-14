package com.popeye.backend.reservation.controller;

import java.util.List;

import com.popeye.auth.MemberPrincipal;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.reservation.dto.MyReservationListResponse;
import com.popeye.backend.reservation.service.ReservationQueryService;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@Tag(name = "예약", description = "로그인한 회원 본인의 예약 조회 API")
@SecurityRequirement(name = "bearerAuth")
class MyReservationListController {

    static final int MAX_SIZE = 100;
    private static final String UNAUTHORIZED_EXAMPLE = "{\"code\":\"UNAUTHORIZED\","
            + "\"message\":\"로그인이 필요하거나 인증 정보가 유효하지 않습니다.\",\"fieldErrors\":[]}";

    private final ReservationQueryService reservations;

    MyReservationListController(ReservationQueryService reservations) {
        this.reservations = reservations;
    }

    @GetMapping(value = "/members/me/reservations", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listMyReservations", summary = "API-14 내 예약 목록 조회",
            description = "로그인한 회원 본인의 확정 예약을 생성 시각 내림차순, 같으면 예약 ID 내림차순으로 조회합니다. "
                    + "다른 회원의 ID는 쿼리나 본문으로 받지 않습니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "200",
                description = "내 예약 목록 조회 성공. 예약이 없거나 마지막 페이지를 넘기면 items는 빈 배열입니다.",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = MyReservationListResponse.class),
                        examples = {
                            @ExampleObject(name = "normalPage", summary = "예약이 있는 페이지", value = """
                                    {
                                      "code": "MY_RESERVATION_LIST",
                                      "data": {
                                        "items": [{
                                          "reservationId": "10001", "reservationNumber": "PE-EXAMPLE-10001",
                                          "popup": {
                                            "popupId": "501", "name": "POP-EYE 체험 팝업",
                                            "location": "서울 성동구", "maxCompanions": 1
                                          },
                                          "timeSlot": {
                                            "slotId": "701", "startsAt": "2026-12-21T13:00:00+09:00",
                                            "endsAt": "2026-12-21T14:00:00+09:00"
                                          },
                                          "createdAt": "2026-12-20T14:00:40+09:00"
                                        }],
                                        "page": 0, "size": 20, "totalElements": 1, "totalPages": 1, "hasNext": false
                                      }
                                    }
                                    """),
                            @ExampleObject(name = "emptyPage", summary = "예약이 없는 경우", value = """
                                    {
                                      "code": "MY_RESERVATION_LIST",
                                      "data": {
                                        "items": [], "page": 0, "size": 20,
                                        "totalElements": 0, "totalPages": 0, "hasNext": false
                                      }
                                    }
                                    """)
                        })),
        @ApiResponse(responseCode = "400",
                description = "페이지 또는 크기가 정수가 아니거나 허용 범위를 벗어났습니다.",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(name = "invalidSize", summary = "최대 크기 초과", value = """
                                {
                                  "code": "VALIDATION_FAILED",
                                  "message": "페이지 조회 조건을 확인해 주세요.",
                                  "fieldErrors": [{"field": "size", "reason": "100 이하의 정수를 입력해 주세요."}]
                                }
                                """))),
        @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 액세스 토큰이 유효하지 않음",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    })
    ResponseEntity<?> listMyReservations(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "0 이상의 페이지 번호")
            @RequestParam(name = "page", defaultValue = "0") int page,
            @Parameter(description = "페이지당 예약 수. 1 이상 100 이하")
            @RequestParam(name = "size", defaultValue = "20") int size) {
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
    ResponseEntity<PopupValidationError> handleInvalidParameter(MethodArgumentTypeMismatchException exception) {
        return invalidPagination(exception.getName(), "정수를 입력해 주세요.");
    }

    private ResponseEntity<PopupValidationError> invalidPagination(String field, String reason) {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PopupValidationError(
                        "VALIDATION_FAILED", "페이지 조회 조건을 확인해 주세요.", List.of(new FieldError(field, reason))));
    }
}
