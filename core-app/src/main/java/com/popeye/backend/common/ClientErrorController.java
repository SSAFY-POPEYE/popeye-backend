package com.popeye.backend.common;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.popeye.web.ApiController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ApiController
@Tag(name = "공통")
class ClientErrorController {

    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final int MAX_MESSAGE_LENGTH = 1_000;
    private static final int MAX_STACK_LENGTH = 4_000;
    private static final int MAX_PATH_LENGTH = 200;
    private static final int MAX_APP_VERSION_LENGTH = 100;
    private static final int MAX_TIMESTAMP_LENGTH = 64;
    private static final Duration DEDUPLICATION_WINDOW = Duration.ofHours(24);
    private static final String EVENT_KEY_PREFIX = "popeye:client-errors:";
    private static final Pattern LOG_CONTROL_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final Pattern STACK_URL_SUFFIX = Pattern.compile(
            "(?i)((?:https?://|(?<![\\w/])/)[^\\s()<>\"'?#]+)[?#][^\\s<>\"']*");
    private static final Logger log = LoggerFactory.getLogger(ClientErrorController.class);
    private static final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();

    private final StringRedisTemplate redis;
    private final Clock clock;

    ClientErrorController(StringRedisTemplate redis, @Qualifier("applicationClock") Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    @PostMapping(value = "/client-errors", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "collectClientError", summary = "API-18 화면 오류 로그 수집",
            description = "인증 없이 화면 오류를 접수합니다. 본문은 최대 16 KiB이며 동일 이벤트는 24시간 동안 중복 기록하지 않습니다.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClientErrorReport.class),
                            examples = @ExampleObject(value = """
                                    {"eventId":"a8b422dd-c601-4cc4-8ec3-9f4ace8f74d0",
                                     "occurredAt":"2026-12-20T14:00:50+09:00","pagePath":"/popups/501/reserve",
                                     "errorType":"RENDER_ERROR","message":"예약 화면을 그리는 중 오류","appVersion":"example-1.0.0"}
                                    """))))
    @ApiResponse(responseCode = "202", description = "오류 접수 또는 같은 이벤트의 중복 접수",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ClientErrorAccepted.class),
                    examples = @ExampleObject(value = """
                            {"code":"CLIENT_ERROR_ACCEPTED","data":{"eventId":"a8b422dd-c601-4cc4-8ec3-9f4ace8f74d0"}}
                            """)))
    @ApiResponse(responseCode = "400", description = "JSON 형식 또는 필드 오류",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ClientErrorResponse.class)))
    @ApiResponse(responseCode = "413", description = "요청 본문 크기 초과",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ClientErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "오류 수집 일시 중단", content = @Content)
    ResponseEntity<?> collect(HttpServletRequest request) throws IOException {
        var receivedAt = clock.instant();
        // Bound the read even if the request does not declare Content-Length.
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            return contentTooLarge();
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            return contentTooLarge();
        }

        try {
            var report = parseReport(body);
            Boolean firstReceipt = redis.opsForValue().setIfAbsent(
                    EVENT_KEY_PREFIX + report.eventId(), "1", DEDUPLICATION_WINDOW);
            if (firstReceipt == null) {
                return unavailable();
            }
            if (firstReceipt) {
                var event = json.createObjectNode()
                        .put("eventId", report.eventId().toString())
                        .put("occurredAt", report.occurredAt().toInstant().toString())
                        .put("receivedAt", receivedAt.toString())
                        .put("pagePath", logValue(report.pagePath()))
                        .put("errorType", report.errorType().name())
                        .put("message", logValue(report.message()));
                if (report.stack() != null) {
                    event.put("stack", logValue(STACK_URL_SUFFIX.matcher(report.stack()).replaceAll("$1")));
                }
                if (report.appVersion() != null) {
                    event.put("appVersion", logValue(report.appVersion()));
                }
                log.warn("client_error {}", json.writeValueAsString(event));
            }
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .body(new ClientErrorAccepted("CLIENT_ERROR_ACCEPTED", new AcceptedEvent(report.eventId())));
        } catch (JacksonException exception) {
            return invalidReport(List.of());
        } catch (InvalidField exception) {
            return invalidReport(List.of(new ClientErrorField(exception.field, exception.getMessage())));
        } catch (DataAccessException exception) {
            return unavailable();
        }
    }

    private static ClientErrorReport parseReport(byte[] body) {
        JsonNode report = json.readTree(body);
        if (!report.isObject()) {
            throw new InvalidField("body", "JSON 객체를 입력해 주세요.");
        }
        UUID eventId = eventId(requiredText(report, "eventId", 36));
        String pagePath = pagePath(requiredText(report, "pagePath", MAX_PATH_LENGTH));
        ErrorType errorType = errorType(requiredText(report, "errorType", 32));
        String message = requiredText(report, "message", MAX_MESSAGE_LENGTH);
        String stack = optionalText(report, "stack", MAX_STACK_LENGTH);
        String appVersion = optionalText(report, "appVersion", MAX_APP_VERSION_LENGTH);
        String occurredAt = requiredText(report, "occurredAt", MAX_TIMESTAMP_LENGTH);
        try {
            return new ClientErrorReport(eventId, OffsetDateTime.parse(occurredAt), pagePath, errorType,
                    message, stack, appVersion);
        } catch (DateTimeParseException exception) {
            throw new InvalidField("occurredAt", "오프셋을 포함한 ISO 8601 시각을 입력해 주세요.");
        }
    }

    private static String optionalText(JsonNode report, String field, int maxLength) {
        JsonNode node = report.path(field);
        return node.isMissingNode() || node.isNull() ? null : text(node, field, maxLength);
    }

    private static String requiredText(JsonNode report, String field, int maxLength) {
        String value = text(report.path(field), field, maxLength);
        if (value.isBlank()) {
            throw new InvalidField(field, "값을 입력해 주세요.");
        }
        return value;
    }

    private static String text(JsonNode node, String field, int maxLength) {
        if (!node.isString()) {
            throw new InvalidField(field, "문자열을 입력해 주세요.");
        }
        String value = node.stringValue();
        if (value.length() > maxLength) {
            throw new InvalidField(field, maxLength + "자 이하로 입력해 주세요.");
        }
        return value;
    }

    private static UUID eventId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException exception) {
            throw new InvalidField("eventId", "UUID 형식을 입력해 주세요.");
        }
        throw new InvalidField("eventId", "UUID 형식을 입력해 주세요.");
    }

    private static ErrorType errorType(String value) {
        try {
            return ErrorType.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new InvalidField("errorType", "정의된 오류 유형을 입력해 주세요.");
        }
    }

    private static String pagePath(String value) {
        try {
            URI uri = URI.create(value);
            if (value.startsWith("/") && !value.startsWith("//") && uri.getRawAuthority() == null) {
                return uri.getRawPath();
            }
        } catch (IllegalArgumentException exception) {
            throw new InvalidField("pagePath", "슬래시로 시작하는 화면 경로를 입력해 주세요.");
        }
        throw new InvalidField("pagePath", "슬래시로 시작하는 화면 경로를 입력해 주세요.");
    }

    private static String logValue(String value) {
        return LOG_CONTROL_CHARACTERS.matcher(value).replaceAll(" ");
    }

    private static ResponseEntity<ClientErrorResponse> contentTooLarge() {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).cacheControl(CacheControl.noStore())
                .body(new ClientErrorResponse("PAYLOAD_TOO_LARGE", "요청 본문은 16 KiB 이하여야 해요.", List.of()));
    }

    private static ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore()).build();
    }

    private static ResponseEntity<ClientErrorResponse> invalidReport(List<ClientErrorField> errors) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(new ClientErrorResponse("VALIDATION_FAILED", "화면 오류 입력값을 확인해 주세요.", errors));
    }

    record ClientErrorReport(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid") UUID eventId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "date-time") OffsetDateTime occurredAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = MAX_PATH_LENGTH) String pagePath,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ErrorType errorType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = MAX_MESSAGE_LENGTH) String message,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, maxLength = MAX_STACK_LENGTH) String stack,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, maxLength = MAX_APP_VERSION_LENGTH) String appVersion) {}

    enum ErrorType { RENDER_ERROR, SCRIPT_ERROR, RESOURCE_LOAD_ERROR }

    record ClientErrorAccepted(String code, AcceptedEvent data) {}

    record AcceptedEvent(UUID eventId) {}

    record ClientErrorResponse(String code, String message, List<ClientErrorField> fieldErrors) {}

    record ClientErrorField(String field, String reason) {}

    private static final class InvalidField extends RuntimeException {
        private final String field;

        private InvalidField(String field, String reason) {
            super(reason);
            this.field = field;
        }
    }
}
