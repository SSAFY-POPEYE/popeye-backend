package com.popeye.backend.popup;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
class PopupListController {

    private final PopupListQuery popupList;
    private final int maxSize;

    PopupListController(PopupListQuery popupList,
                        @Value("${popeye.popups.pagination.default-size}") int defaultSize,
                        @Value("${popeye.popups.pagination.max-size}") int maxSize) {
        if (defaultSize < 1 || defaultSize > maxSize) {
            throw new IllegalArgumentException("popeye.popups.pagination requires 1 <= default-size <= max-size");
        }
        this.popupList = popupList;
        this.maxSize = maxSize;
    }

    @GetMapping("/popups")
    ResponseEntity<?> listPopups(
            @RequestParam(name = "page", defaultValue = "${popeye.popups.pagination.default-page}") int page,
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
        return ResponseEntity.ok(popupList.findPage(page, size));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ValidationError> handleInvalidParameter(MethodArgumentTypeMismatchException exception) {
        return invalidPagination(exception.getName(), "정수를 입력해 주세요.");
    }

    private ResponseEntity<ValidationError> invalidPagination(String field, String reason) {
        return ResponseEntity.badRequest().body(new ValidationError(
                "VALIDATION_FAILED", "페이지 조회 조건을 확인해 주세요.", List.of(new FieldError(field, reason))));
    }

    record ValidationError(String code, String message, List<FieldError> fieldErrors) {}

    record FieldError(String field, String reason) {}
}
