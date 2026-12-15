package com.popeye.backend.popup.controller;

import java.util.List;

import com.popeye.backend.common.ApiErrorResponse;
import com.popeye.backend.popup.dto.PopupListResponse;
import com.popeye.backend.popup.dto.PopupValidationError;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import com.popeye.backend.popup.service.PopupListService;
import com.popeye.web.ApiController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@ApiController
@Tag(name = "팝업", description = "인증 없이 조회하는 공개 팝업 API")
public class PopupListController {

    private final PopupListService popupList;
    private final int maxSize;

    PopupListController(PopupListService popupList,
                        @Value("${popeye.popups.pagination.default-size}") int defaultSize,
                        @Value("${popeye.popups.pagination.max-size}") int maxSize) {
        if (defaultSize < 1 || defaultSize > maxSize) {
            throw new IllegalArgumentException("popeye.popups.pagination requires 1 <= default-size <= max-size");
        }
        this.popupList = popupList;
        this.maxSize = maxSize;
    }

    @GetMapping(value = "/popups", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listPopups", summary = "API-03 팝업 목록 조회",
            description = "운영 종료 전의 공개 팝업을 예약 오픈 시각과 팝업 ID 순서로 조회합니다. "
                    + "등록된 회차가 없는 공개 팝업도 목록에 포함합니다.")
    @ApiResponses({
        @ApiResponse(responseCode = "200",
                description = "팝업 목록 조회 성공. 조회 대상이 없거나 마지막 페이지를 넘기면 items는 빈 배열입니다.",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = PopupListResponse.class),
                        examples = {
                            @ExampleObject(name = "normalPage", summary = "팝업이 있는 페이지", value = """
                                    {
                                      "code": "POPUP_LIST",
                                      "data": {
                                        "items": [{
                                          "popupId": "501", "name": "POP-EYE 체험 팝업", "location": "서울 성동구",
                                          "operationStartDate": "2026-12-21", "operationEndDate": "2026-12-23",
                                          "bookingOpensAt": "2026-12-20T14:00:00+09:00", "status": "UPCOMING"
                                        }],
                                        "page": 0, "size": 20, "totalElements": 1, "totalPages": 1, "hasNext": false
                                      }
                                    }
                                    """),
                            @ExampleObject(name = "emptyPage", summary = "마지막 페이지를 넘긴 경우", value = """
                                    {
                                      "code": "POPUP_LIST",
                                      "data": {
                                        "items": [], "page": 10000, "size": 20,
                                        "totalElements": 453, "totalPages": 23, "hasNext": false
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
                        examples = @ExampleObject(name = "invalidPage", summary = "음수 페이지 요청", value = """
                                {
                                  "code": "VALIDATION_FAILED",
                                  "message": "페이지 조회 조건을 확인해 주세요.",
                                  "fieldErrors": [{"field": "page", "reason": "0 이상의 정수를 입력해 주세요."}]
                                }
                                """))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR",
                headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                        schema = @Schema(type = "string", example = "no-store")),
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    ResponseEntity<?> listPopups(
            @Parameter(description = "0 이상의 페이지 번호. 생략하면 서버의 기본값을 사용합니다.")
            @RequestParam(name = "page", defaultValue = "${popeye.popups.pagination.default-page}") int page,
            @Parameter(description = "페이지당 팝업 수. 1 이상이며 기본 최대값은 100입니다. 최대값은 서버 설정으로 변경할 수 있습니다.")
            @RequestParam(name = "size", defaultValue = "${popeye.popups.pagination.default-size}") int size) {
        if (page < 0) {
            return invalidPagination("page", "0 이상의 정수를 입력해 주세요.");
        }
        if (size < 1) {
            return invalidPagination("size", "1 이상의 정수를 입력해 주세요.");
        }
        if (size > maxSize) {
            return invalidPagination("size", maxSize + " 이하의 정수를 입력해 주세요.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(popupList.findPage(page, size));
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
