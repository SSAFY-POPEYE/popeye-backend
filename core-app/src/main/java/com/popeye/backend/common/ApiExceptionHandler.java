package com.popeye.backend.common;

import java.util.List;

import com.popeye.backend.common.ApiErrorResponse.FieldError;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@Hidden
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldError> fields = status.value() == HttpStatus.BAD_REQUEST.value()
                ? fieldErrors(exception) : List.of();
        var error = ApiErrorResponse.frameworkError(status, headers, fields);
        return super.handleExceptionInternal(exception, error.getBody(), error.getHeaders(), status, request);
    }

    private List<FieldError> fieldErrors(Exception exception) {
        return switch (exception) {
            case MissingServletRequestParameterException missing ->
                    List.of(new FieldError(missing.getParameterName(), "필수 요청 값을 입력해 주세요."));
            case MissingRequestHeaderException missing ->
                    List.of(new FieldError(missing.getHeaderName(), "필수 요청 헤더를 보내 주세요."));
            case MissingServletRequestPartException missing ->
                    List.of(new FieldError(missing.getRequestPartName(), "필수 요청 항목을 보내 주세요."));
            case MethodArgumentTypeMismatchException mismatch ->
                    List.of(new FieldError(mismatch.getName(), "값의 형식을 확인해 주세요."));
            case MethodArgumentNotValidException invalid -> invalid.getBindingResult().getFieldErrors().stream()
                    .map(error -> new FieldError(error.getField(), "값을 확인해 주세요."))
                    .distinct()
                    .toList();
            default -> List.of();
        };
    }
}
