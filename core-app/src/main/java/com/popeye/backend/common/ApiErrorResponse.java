package com.popeye.backend.common;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

public record ApiErrorResponse(String code, String message, List<FieldError> fieldErrors) {
    public record FieldError(String field, String reason) {}

    static ResponseEntity<Object> frameworkError(HttpStatusCode status, HttpHeaders headers,
            List<FieldError> fields) {
        ApiErrorResponse error = switch (status.value()) {
            case 400 -> new ApiErrorResponse("VALIDATION_FAILED", "입력한 내용을 확인해 주세요.", fields);
            case 415 -> new ApiErrorResponse("UNSUPPORTED_MEDIA_TYPE", "요청의 Content-Type을 확인해 주세요.", List.of());
            case 500 -> new ApiErrorResponse("INTERNAL_ERROR", "요청을 처리하지 못했어요.", List.of());
            default -> new ApiErrorResponse("HTTP_" + status.value(), "요청을 처리하지 못했어요.", List.of());
        };
        return ResponseEntity.status(status)
                .headers(headers)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(error);
    }
}
