package com.popeye.backend.report;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.popeye.backend.common.ApiErrorResponse.FieldError;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record AdminReportCreateRequest(UUID key, Instant from, Instant to, String memo) {
    private static final JsonMapper JSON = new JsonMapper();

    static AdminReportCreateRequest parse(List<String> keys, byte[] body, Instant now) {
        var errors = new ArrayList<FieldError>();
        UUID key = parseKey(keys, errors);
        JsonNode fields;
        try {
            fields = body == null ? null : JSON.readTree(body);
        } catch (JacksonException exception) {
            fields = null;
        }

        Instant from = time(fields, "from", errors);
        Instant to = time(fields, "to", errors);
        String memo = text(fields, "memo");
        if (memo == null || memo.isBlank() || memo.getBytes(StandardCharsets.UTF_8).length > 65_535) {
            errors.add(new FieldError("memo", "비어 있지 않은 메모를 입력해 주세요. 최대 크기는 65,535바이트예요."));
        }
        if (from != null && to != null && (!from.isBefore(to) || to.isAfter(now)
                || Duration.between(from, to).compareTo(Duration.ofHours(1)) > 0)) {
            errors.add(new FieldError("to", "시작보다 늦고 현재 시각 이내인 60분 이하의 구간을 골라 주세요."));
        }
        if (!errors.isEmpty()) throw new Invalid(List.copyOf(errors));
        return new AdminReportCreateRequest(key, from, to, memo);
    }

    private static UUID parseKey(List<String> keys, List<FieldError> errors) {
        if (keys.size() == 1) {
            String value = keys.getFirst();
            try {
                UUID key = UUID.fromString(value);
                if (key.toString().equalsIgnoreCase(value)) return key;
            } catch (IllegalArgumentException ignored) {
                // Missing, repeated and malformed keys use the same error.
            }
        }
        errors.add(new FieldError("Idempotency-Key", "UUID 하나가 필요해요."));
        return null;
    }

    private static Instant time(JsonNode fields, String field, List<FieldError> errors) {
        String value = text(fields, field);
        if (value != null) {
            try {
                Instant parsed = OffsetDateTime.parse(value).toInstant();
                int utcYear = parsed.atOffset(ZoneOffset.UTC).getYear();
                if (utcYear >= 1000 && utcYear <= 9999 && parsed.getNano() % 1_000 == 0) return parsed;
            } catch (DateTimeParseException ignored) {
                // Use the same field error as other unsupported timestamps.
            }
        }
        errors.add(new FieldError(field, "시간대 오프셋을 포함하고 소수 초가 6자리 이하인 시각을 입력해 주세요."));
        return null;
    }

    private static String text(JsonNode fields, String name) {
        if (fields == null || !fields.isObject()) return null;
        JsonNode node = fields.path(name);
        return node.isString() ? node.asString() : null;
    }

    static final class Invalid extends RuntimeException {
        final List<FieldError> errors;

        Invalid(List<FieldError> errors) {
            this.errors = errors;
        }
    }
}
