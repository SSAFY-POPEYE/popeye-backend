package com.popeye.backend.popup.service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.popeye.backend.popup.dto.PopupCreateRequest;
import com.popeye.backend.popup.dto.PopupCreateRequest.TimeSlot;
import com.popeye.backend.popup.dto.PopupValidationError.FieldError;
import tools.jackson.databind.JsonNode;

public final class PopupCreateValidation {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Set<String> FIELDS = Set.of("name", "location", "description", "operationStartDate",
            "operationEndDate", "bookingOpensAt", "maxCompanions", "timeSlots");
    private static final Set<String> SLOT_FIELDS = Set.of("startsAt", "endsAt", "capacity");
    private final List<FieldError> errors = new ArrayList<>();

    private PopupCreateValidation() {}

    public static PopupCreateRequest parse(JsonNode body) {
        var validation = new PopupCreateValidation();
        return validation.read(body);
    }

    private PopupCreateRequest read(JsonNode body) {
        if (body == null || !body.isObject()) throw new Invalid(List.of(new FieldError("body", "JSON 객체가 필요해요.")));
        unknown(body, FIELDS, "");
        String name = text(body.get("name"), "name", 200, true);
        String location = text(body.get("location"), "location", 255, true);
        String description = text(body.get("description"), "description", 10000, false);
        LocalDate start = date(body.get("operationStartDate"), "operationStartDate");
        LocalDate end = date(body.get("operationEndDate"), "operationEndDate");
        var opening = time(body.get("bookingOpensAt"), "bookingOpensAt", false);
        int companions = integer(body.get("maxCompanions"), "maxCompanions", 0, 10);
        if (start != null && end != null && start.isAfter(end)) {
            error("operationStartDate", "운영 시작일은 종료일보다 늦을 수 없어요.");
            error("operationEndDate", "운영 종료일은 시작일보다 빠를 수 없어요.");
        }
        var slots = new ArrayList<TimeSlot>();
        JsonNode values = body.get("timeSlots");
        if (values == null || !values.isArray() || values.size() < 1 || values.size() > 500) {
            error("timeSlots", "시간대는 1~500개가 필요해요.");
        } else {
            for (int i = 0; i < values.size(); i++) {
                var node = values.get(i);
                String path = "timeSlots[" + i + "]";
                if (!node.isObject()) { error("timeSlots", "시간대는 JSON 객체여야 해요."); continue; }
                unknown(node, SLOT_FIELDS, path + ".");
                var from = time(node.get("startsAt"), path + ".startsAt", true);
                var until = time(node.get("endsAt"), path + ".endsAt", true);
                int capacity = integer(node.get("capacity"), path + ".capacity", 1, 10000);
                if (from != null && start != null && end != null
                        && (from.atZone(SEOUL).toLocalDate().isBefore(start) || from.atZone(SEOUL).toLocalDate().isAfter(end)))
                    error(path + ".startsAt", "운영 기간 안의 시간이어야 해요.");
                if (until != null && start != null && end != null
                        && (until.isBefore(start.atStartOfDay(SEOUL).toInstant())
                        || until.isAfter(end.plusDays(1).atStartOfDay(SEOUL).toInstant())))
                    error(path + ".endsAt", "운영 기간 안의 시간이어야 해요.");
                if (from != null && until != null) {
                    var startDay = from.atZone(SEOUL).toLocalDate();
                    boolean sameDay = startDay.equals(until.atZone(SEOUL).toLocalDate());
                    boolean nextMidnight = until.equals(startDay.plusDays(1).atStartOfDay(SEOUL).toInstant());
                    if (!sameDay && !nextMidnight)
                        error(path + ".endsAt", "시간대는 같은 날짜 또는 바로 다음 날 자정까지여야 해요.");
                    if (!from.isBefore(until)) {
                        error(path + ".startsAt", "시작은 종료보다 빨라야 해요.");
                        error(path + ".endsAt", "종료는 시작보다 늦어야 해요.");
                    }
                    for (var previous : slots) {
                        if (from.isBefore(previous.endsAt()) && until.isAfter(previous.startsAt())) {
                            error(path + ".startsAt", "다른 시간대와 겹칠 수 없어요."); break;
                        }
                    }
                    slots.add(new TimeSlot(from, until, capacity));
                }
            }
        }
        if (opening != null && slots.stream().anyMatch(slot -> !opening.isBefore(slot.startsAt())))
            error("bookingOpensAt", "예약 오픈은 가장 빠른 시간대보다 빨라야 해요.");
        if (!errors.isEmpty()) throw new Invalid(errors);
        return new PopupCreateRequest(name, location, description, start, end, opening, companions, List.copyOf(slots));
    }

    private void unknown(JsonNode node, Set<String> allowed, String prefix) {
        for (String field : node.propertyNames()) if (!allowed.contains(field)) error(prefix + field, "지원하지 않는 필드예요.");
    }

    private String text(JsonNode node, String field, int maximum, boolean strip) {
        if (node == null || !node.isString()) { error(field, "문자열이 필요해요."); return null; }
        String value = strip ? node.asString().strip() : node.asString();
        if (value.isBlank() || value.codePointCount(0, value.length()) > maximum) error(field, "필수 문자열의 길이를 확인해주세요.");
        return value;
    }

    private int integer(JsonNode node, String field, int minimum, int maximum) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()
                || node.intValue() < minimum || node.intValue() > maximum) {
            error(field, minimum + "~" + maximum + " 사이의 정수가 필요해요."); return 0;
        }
        return node.intValue();
    }

    private LocalDate date(JsonNode node, String field) {
        try {
            if (node == null || !node.isString() || !node.asString().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
                throw new DateTimeParseException("date", "", 0);
            return LocalDate.parse(node.asString());
        } catch (DateTimeParseException exception) { error(field, "유효한 YYYY-MM-DD 날짜가 필요해요."); return null; }
    }

    private java.time.Instant time(JsonNode node, String field, boolean minutePrecision) {
        try {
            if (node == null || !node.isString()) throw new DateTimeParseException("time", "", 0);
            var value = OffsetDateTime.parse(node.asString());
            if (minutePrecision && (value.getSecond() != 0 || value.getNano() != 0))
                error(field, "시간대는 분 단위여야 해요.");
            return value.toInstant();
        } catch (DateTimeParseException exception) { error(field, "오프셋을 포함한 날짜와 시간이 필요해요."); return null; }
    }

    private void error(String field, String reason) { errors.add(new FieldError(field, reason)); }

    public static final class Invalid extends RuntimeException {
        private final List<FieldError> errors;
        public Invalid(List<FieldError> errors) { super("입력값을 확인해주세요."); this.errors = List.copyOf(errors); }
        public List<FieldError> errors() { return errors; }
    }
}
