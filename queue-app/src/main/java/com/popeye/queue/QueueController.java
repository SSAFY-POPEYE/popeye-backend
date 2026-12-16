package com.popeye.queue;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;

import com.popeye.auth.MemberPrincipal;
import com.popeye.web.ApiController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@ApiController
public class QueueController {
    private final QueueService queue;
    public QueueController(QueueService queue) { this.queue = queue; }
    public record FieldError(String field, String reason) {}
    public record Error(String code, String message, List<FieldError> fieldErrors) {}
    private static class Invalid extends RuntimeException {
        final List<String> fields;
        Invalid(String field) { this.fields = List.of(field); }
        Invalid(List<String> fields) { this.fields = List.copyOf(fields); }
    }

    @GetMapping(value="/popups/{popupId}/me", produces=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> me(@PathVariable String popupId, @AuthenticationPrincipal MemberPrincipal member) {
        return privateReply(200, queue.me(member.memberId(), id(popupId)));
    }
    @PostMapping(value="/popups/{popupId}/queue/tickets", produces=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> issue(@PathVariable String popupId, @AuthenticationPrincipal MemberPrincipal member,
                            @RequestBody(required=false) JsonNode body) {
        var input = input(popupId, body, "requeueFromTicketId", false);
        var outcome = queue.issue(member.memberId(), input.popup(), input.value());
        return privateReply(outcome.status(), outcome.reply());
    }
    @GetMapping(value="/popups/{popupId}/queue/status", produces=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> snapshot(@PathVariable String popupId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "public, max-age=0, s-maxage=1, must-revalidate")
                .body(queue.snapshot(id(popupId)));
    }
    @PostMapping(value="/popups/{popupId}/entry", produces=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> enter(@PathVariable String popupId, @AuthenticationPrincipal MemberPrincipal member,
                            @RequestBody(required=false) JsonNode body) {
        var input = input(popupId, body, "ticketId", true);
        return privateReply(200, queue.enter(member.memberId(), input.popup(), input.value()));
    }
    @PostMapping(value="/popups/{popupId}/entry/start", produces=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> start(@PathVariable String popupId, @AuthenticationPrincipal MemberPrincipal member,
                            HttpServletRequest request) {
        long popup = id(popupId);
        var tokens = Collections.list(request.getHeaders("X-Entry-Token"));
        String token = tokens.size() == 1 && !tokens.getFirst().isBlank() && !tokens.getFirst().contains(",")
                ? tokens.getFirst() : null;
        return privateReply(200, queue.start(member.memberId(), popup, token));
    }

    @ExceptionHandler(QueueFailure.class)
    ResponseEntity<?> failure(QueueFailure failure) {
        String message = switch (failure.code) {
            case "POPUP_NOT_FOUND" -> "찾을 수 없는 팝업이에요";
            case "QUEUE_NOT_OPEN" -> "아직 번호표 발급 시간이 아니에요.";
            case "TURN_MISSED" -> "입장 기한이 지났어요. 상태를 확인한 뒤 다시 줄을 서 주세요.";
            case "ENTRY_EXPIRED" -> "예약 가능 시간이 지났어요.";
            case "QUEUE_TICKET_CHANGED" -> "현재 번호표를 다시 확인해 주세요.";
            case "ALREADY_ENTERED" -> "이미 입장했어요. 기존 입장 권한을 확인해 주세요.";
            case "ALREADY_RESERVED" -> "이미 확정된 예약이 있어요.";
            case "NO_TICKET" -> "본인의 번호표를 확인해 주세요.";
            case "NOT_YOUR_TURN" -> "아직 입장 차례가 아니에요.";
            case "NOT_ENTERED" -> "해당 팝업에 입장해 주세요.";
            case "ENTRY_NOT_STARTED" -> "예약 제한 시간을 먼저 시작해 주세요.";
            case "REQUEST_IN_PROGRESS" -> "예약 요청을 처리하고 있어요. 결과를 확인해 주세요.";
            default -> "잠시 후 다시 확인해 주세요.";
        };
        var response = ResponseEntity.status(failure.status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON);
        if (failure.status == 503) response.header(HttpHeaders.RETRY_AFTER, "1");
        return response.body(new Error(failure.code, message, List.of()));
    }
    @ExceptionHandler(Invalid.class)
    ResponseEntity<?> invalid(Invalid error) {
        return privateReply(400, new Error("VALIDATION_FAILED", "입력값을 확인해 주세요.",
                error.fields.stream().map(field -> new FieldError(field, "올바른 " + field + " 값을 입력해 주세요.")).toList()));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> invalidJson() { return invalid(new Invalid("body")); }

    private static ResponseEntity<?> privateReply(int status, Object body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore()).body(body);
    }
    private static long id(String value) {
        try { if (value.matches("[0-9]+")) { long id = Long.parseLong(value); if (id > 0) return id; } }
        catch (NumberFormatException ignored) { /* produce the same field validation error */ }
        throw new Invalid("popupId");
    }
    private record Input(long popup, String value) {}
    private static Input input(String popupId, JsonNode body, String name, boolean required) {
        List<String> errors = new ArrayList<>();
        long popup = 0;
        String value = null;
        try { popup = id(popupId); } catch (Invalid invalid) { errors.addAll(invalid.fields); }
        try { value = field(body, name, required); } catch (Invalid invalid) { errors.addAll(invalid.fields); }
        if (!errors.isEmpty()) throw new Invalid(errors);
        return new Input(popup, value);
    }
    private static String field(JsonNode body, String name, boolean required) {
        if (body == null || body.isNull()) { if (!required) return null; throw new Invalid(name); }
        if (!body.isObject()) throw new Invalid(name);
        var value = body.path(name);
        if (!required && value.isMissingNode()) return null;
        if (!value.isString() || value.asString().isBlank()) throw new Invalid(name);
        return value.asString();
    }
}
