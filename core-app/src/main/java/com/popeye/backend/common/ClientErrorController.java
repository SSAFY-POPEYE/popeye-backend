package com.popeye.backend.common;

import java.io.IOException;
import java.net.URI;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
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

    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_MESSAGE_LENGTH = 2_048;
    private static final int MAX_STACK_LENGTH = 8_192;
    private static final int MAX_URL_LENGTH = 2_048;
    private static final int MAX_TIMESTAMP_LENGTH = 64;
    private static final Pattern LOG_CONTROL_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final Logger log = LoggerFactory.getLogger(ClientErrorController.class);
    private static final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();

    @PostMapping(value = "/client-errors", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "collectClientError", summary = "API-18 화면 오류 로그 수집",
            description = "인증 없이 화면 오류를 접수합니다. 64 KiB 이하의 JSON을 받으며 URL은 경로만 기록합니다.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClientErrorReport.class),
                            examples = @ExampleObject(value = """
                                    {"message":"Cannot read properties of undefined","stack":"at renderQueue (queue.js:42:9)",
                                     "url":"/popups/12/queue","occurredAt":"2026-12-18T14:03:12+09:00"}
                                    """))))
    @ApiResponse(responseCode = "204", description = "오류 기록 완료", content = @Content)
    @ApiResponse(responseCode = "400", description = "JSON 형식 또는 필드 오류",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ClientErrorResponse.class)))
    @ApiResponse(responseCode = "413", description = "요청 본문 크기 초과", content = @Content)
    ResponseEntity<?> collect(HttpServletRequest request) throws IOException {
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
            var event = json.createObjectNode()
                    .put("message", logValue(report.message()))
                    .put("stack", logValue(report.stack()))
                    .put("url", logValue(report.url()))
                    .put("occurredAt", report.occurredAt().toInstant().toString());
            log.warn("client_error {}", json.writeValueAsString(event));
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } catch (JacksonException exception) {
            return invalidReport(List.of());
        } catch (InvalidField exception) {
            return invalidReport(List.of(new ClientErrorField(exception.field, exception.getMessage())));
        }
    }

    private static ClientErrorReport parseReport(byte[] body) {
        JsonNode report = json.readTree(body);
        if (!report.isObject()) {
            throw new InvalidField("body", "JSON 객체를 입력해 주세요.");
        }
        String message = requiredText(report, "message", MAX_MESSAGE_LENGTH);
        JsonNode stackValue = report.path("stack");
        String stack = stackValue.isMissingNode() || stackValue.isNull()
                ? "" : text(stackValue, "stack", MAX_STACK_LENGTH);
        String url = pagePath(requiredText(report, "url", MAX_URL_LENGTH));
        String occurredAt = requiredText(report, "occurredAt", MAX_TIMESTAMP_LENGTH);
        try {
            return new ClientErrorReport(message, stack, url, OffsetDateTime.parse(occurredAt));
        } catch (DateTimeParseException exception) {
            throw new InvalidField("occurredAt", "오프셋을 포함한 ISO 8601 시각을 입력해 주세요.");
        }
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

    private static String pagePath(String value) {
        try {
            URI uri = URI.create(value);
            if (uri.getHost() != null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                return uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            }
            if (!uri.isAbsolute() && uri.getRawAuthority() == null && value.startsWith("/")) {
                return uri.getRawPath();
            }
        } catch (IllegalArgumentException exception) {
            throw new InvalidField("url", "페이지 경로 또는 HTTP(S) URL을 입력해 주세요.");
        }
        throw new InvalidField("url", "페이지 경로 또는 HTTP(S) URL을 입력해 주세요.");
    }

    private static String logValue(String value) {
        return LOG_CONTROL_CHARACTERS.matcher(value).replaceAll(" ");
    }

    private static ResponseEntity<Void> contentTooLarge() {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).cacheControl(CacheControl.noStore()).build();
    }

    private static ResponseEntity<ClientErrorResponse> invalidReport(List<ClientErrorField> errors) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(new ClientErrorResponse("VALIDATION_FAILED", "화면 오류 입력값을 확인해 주세요.", errors));
    }

    record ClientErrorReport(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = MAX_MESSAGE_LENGTH) String message,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, maxLength = MAX_STACK_LENGTH) String stack,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = MAX_URL_LENGTH) String url,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "date-time") OffsetDateTime occurredAt) {}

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
