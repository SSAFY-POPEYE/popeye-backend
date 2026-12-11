package com.popeye.backend.popup.dto;

import java.util.List;

public record PopupValidationError(String code, String message, List<FieldError> fieldErrors) {

    public record FieldError(String field, String reason) {}
}
