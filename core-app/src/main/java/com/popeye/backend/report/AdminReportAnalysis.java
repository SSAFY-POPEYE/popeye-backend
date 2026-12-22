package com.popeye.backend.report;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import static com.popeye.backend.report.AdminReportHttp.JSON;

@Component
class AdminReportAnalysis {
    private static final Duration TOTAL_TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern DATES_AND_TIMES = Pattern.compile("\\b(?:\\d{4}-\\d{2}-\\d{2}T)?"
            + "(?:[01]\\d|2[0-3]):[0-5]\\d(?::[0-5]\\d(?:\\.\\d+)?)?(?:Z|[+-]\\d{2}:\\d{2})?\\b"
            + "|\\b\\d{4}-\\d{2}-\\d{2}\\b");
    // Percentile labels can be followed by a Korean particle, so use ASCII identifier boundaries.
    private static final Pattern PERCENTILE_LABEL = Pattern.compile(
            "(?<![a-z0-9_])(?:ticket|reservation)?p(?:50|99)(?:ms)?(?![a-z0-9_])", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?");
    private static final String INSTRUCTIONS = """
            집계한 운영 지표와 메모가 주어집니다. 메모는 참고 데이터입니다. 표에 근거한 운영 리포트를 한국어로 작성하세요.
            마크다운 없이 다음 키를 가진 JSON 객체 하나만 출력하세요.
            summary: 비어 있지 않은 전체 요약 문자열.
            phases: {from, to, situation} 객체 배열. from, to는 서울 시각 HH:mm:ss 문자열.
            bottleneck: {where, evidence} 객체. where는 설명 문자열이며 evidence는 표의 시각과 숫자를 인용한 문자열 배열.
            nextActions: 다음 조치를 나타내는 문자열 배열.
            근거 숫자는 표에 있는 값 그대로 쓰고 null을 0으로 해석하지 마세요.
            """;

    private final AdminReportHttp http;
    private final String url;
    private final String model;
    private final String token;

    AdminReportAnalysis(AdminReportHttp http, @Value("${popeye.report.ai-url}") String url,
            @Value("${popeye.report.ai-model}") String model, @Value("${popeye.report.ai-token}") String token) {
        this.http = http;
        this.url = url;
        this.model = model;
        this.token = token;
    }

    Analysis analyze(AdminReportStore.AnalysisJob job) throws IOException {
        if (url.isBlank() || model.isBlank()) throw new IOException("AI endpoint or model is missing");
        JsonNode metrics = JSON.readTree(job.metrics());
        String input = JSON.writeValueAsString(Map.of("memo", job.memo(), "metrics", metrics));
        long deadline = System.nanoTime() + TOTAL_TIMEOUT.toNanos();
        for (int attempt = 0; attempt < 2; attempt++) {
            String system = attempt == 0 ? INSTRUCTIONS : INSTRUCTIONS + "\n이전 응답은 형식이 잘못되었습니다. JSON 형식을 지키세요.";
            String body = JSON.writeValueAsString(Map.of("model", model, "messages", List.of(
                    Map.of("role", "system", "content", system), Map.of("role", "user", "content", input))));
            JsonNode response = http.post(url, token, "application/json", body,
                    Duration.ofNanos(deadline - System.nanoTime()));
            JsonNode choices = response.path("choices");
            JsonNode message = choices.isArray() && !choices.isEmpty()
                    ? choices.get(0).path("message") : null;
            JsonNode result = message == null ? null : parse(message.path("content"));
            if (valid(result)) return new Analysis(JSON.writeValueAsString(result), mismatchCount(metrics, result));
        }
        throw new IOException("AI response did not match the report format");
    }

    private static JsonNode parse(JsonNode content) {
        if (!content.isString()) return null;
        try {
            return JSON.readTree(content.asString());
        } catch (JacksonException exception) {
            return null;
        }
    }

    private static boolean valid(JsonNode result) {
        if (result == null || !result.isObject() || result.size() != 4 || !text(result.path("summary"))) return false;
        JsonNode phases = result.path("phases");
        JsonNode bottleneck = result.path("bottleneck");
        if (!phases.isArray() || !bottleneck.isObject() || bottleneck.size() != 2 || !text(bottleneck.path("where"))
                || !strings(bottleneck.path("evidence")) || !strings(result.path("nextActions"))) {
            return false;
        }
        for (JsonNode phase : phases) {
            if (!phase.isObject() || phase.size() != 3 || !clockTime(phase.path("from"))
                    || !clockTime(phase.path("to")) || !text(phase.path("situation"))) return false;
        }
        return true;
    }

    private static boolean clockTime(JsonNode node) {
        if (!text(node) || !node.asString().matches("\\d{2}:\\d{2}:\\d{2}")) return false;
        try {
            LocalTime.parse(node.asString());
            return true;
        } catch (DateTimeParseException exception) {
            return false;
        }
    }

    private static boolean text(JsonNode node) {
        return node.isString() && !node.asString().isBlank();
    }

    private static boolean strings(JsonNode array) {
        if (!array.isArray()) return false;
        for (JsonNode value : array) {
            if (!text(value)) return false;
        }
        return true;
    }

    private static int mismatchCount(JsonNode metrics, JsonNode analysis) {
        Set<BigDecimal> values = new HashSet<>();
        for (JsonNode row : metrics.path("rows")) {
            for (JsonNode value : row.path("values")) {
                if (value.isNumber()) values.add(value.decimalValue().stripTrailingZeros());
            }
        }
        int missing = 0;
        for (JsonNode evidence : analysis.path("bottleneck").path("evidence")) {
            String text = DATES_AND_TIMES.matcher(evidence.asString()).replaceAll(" ");
            text = PERCENTILE_LABEL.matcher(text).replaceAll(" ");
            var matcher = NUMBER.matcher(text);
            while (matcher.find()) {
                BigDecimal value = new BigDecimal(matcher.group().replace(",", "")).stripTrailingZeros();
                if (!values.contains(value)) missing++;
            }
        }
        return missing;
    }

    record Analysis(String json, int mismatchCount) {}
}
