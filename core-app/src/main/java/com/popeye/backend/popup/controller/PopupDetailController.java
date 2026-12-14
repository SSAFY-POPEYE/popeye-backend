package com.popeye.backend.popup.controller;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import com.popeye.backend.popup.dto.PopupDetailResponse;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.service.PopupDetailService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "팝업", description = "인증 없이 조회하는 공개 팝업 API")
class PopupDetailController {

    private static final Pattern DECIMAL_ID = Pattern.compile("[0-9]+");
    private static final String INVALID_ID_MESSAGE = "팝업 ID를 확인해 주세요.";
    private static final String INVALID_ID_REASON = "팝업 ID는 1 이상 9223372036854775807 이하의 정수여야 해요.";
    private static final String NOT_FOUND_MESSAGE = "찾을 수 없는 팝업이에요.";
    private static final String INVALID_ID_EXAMPLE = "{\"code\":\"VALIDATION_FAILED\",\"message\":\""
            + INVALID_ID_MESSAGE + "\",\"fieldErrors\":[{\"field\":\"popupId\",\"reason\":\""
            + INVALID_ID_REASON + "\"}]}";
    private static final String NOT_FOUND_EXAMPLE = "{\"code\":\"POPUP_NOT_FOUND\",\"message\":\""
            + NOT_FOUND_MESSAGE + "\",\"fieldErrors\":[]}";

    private final PopupDetailService popupDetail;

    PopupDetailController(PopupDetailService popupDetail) {
        this.popupDetail = popupDetail;
    }

    @GetMapping(value = "/popups/{popupId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getPopupDetail", summary = "API-04 팝업 상세 조회",
            description = "인증 없이 운영 종료 이전의 공개 팝업을 조회합니다. 공개 응답은 캐시하지 않습니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "팝업 상세 조회 성공",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupDetailResponse.class),
                        examples = @ExampleObject(value = """
                                {
                                  "code": "POPUP_DETAIL",
                                  "data": {
                                    "popupId": "501", "name": "POP-EYE 체험 팝업", "location": "서울 성동구",
                                    "description": "팝업 소개", "operationStartDate": "2026-12-21",
                                    "operationEndDate": "2026-12-23", "bookingOpensAt": "2026-12-20T14:00:00+09:00",
                                    "maxCompanions": 1, "status": "UPCOMING",
                                    "timeSlots": [{
                                      "slotId": "701", "startsAt": "2026-12-21T13:00:00+09:00",
                                      "endsAt": "2026-12-21T14:00:00+09:00"
                                    }]
                                  }
                                }
                                """))),
        @ApiResponse(responseCode = "400", description = "팝업 ID 형식 또는 범위 오류",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = INVALID_ID_EXAMPLE))),
        @ApiResponse(responseCode = "404", description = "없거나 숨김 상태이거나 운영이 종료된 팝업",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupValidationError.class),
                        examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    })
    ResponseEntity<?> getPopupDetail(
            @Parameter(description = "양의 정수를 나타내는 팝업 ID 문자열", example = "501")
            @PathVariable String popupId) {
        long id;
        try {
            id = DECIMAL_ID.matcher(popupId).matches() ? Long.parseLong(popupId) : 0;
        } catch (NumberFormatException exception) {
            return invalidId();
        }
        if (id < 1) {
            return invalidId();
        }

        Optional<PopupDetailResponse> detail = popupDetail.findDetail(id);
        if (detail.isEmpty()) {
            return error(HttpStatus.NOT_FOUND, "POPUP_NOT_FOUND", NOT_FOUND_MESSAGE, List.of());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail.get());
    }

    private ResponseEntity<PopupValidationError> invalidId() {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", INVALID_ID_MESSAGE,
                List.of(new FieldError("popupId", INVALID_ID_REASON)));
    }

    private ResponseEntity<PopupValidationError> error(HttpStatus status, String code, String message,
                                                       List<FieldError> fields) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(new PopupValidationError(code, message, fields));
    }
}
