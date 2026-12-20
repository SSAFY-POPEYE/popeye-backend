package com.popeye.backend.report;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

@Component
class AdminReportMetrics {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final BigDecimal ONE_MILLISECOND = new BigDecimal("0.001");
    private static final List<String> METRICS = List.of("ticketRequests", "ticketSucceeded", "ticketRejected",
            "ticketP50Ms", "ticketP99Ms", "queueWaiting", "currentEntryNumber", "reservationRequests",
            "reservationSucceeded", "reservationSoldOut", "reservationP50Ms", "reservationP99Ms", "serverErrors",
            "dbConnectionWaits", "redisResponseMs");

    private final AdminReportHttp http;
    private final String url;
    private final String token;
    private final String query;

    AdminReportMetrics(AdminReportHttp http, @Value("${popeye.report.prometheus-url}") String url,
            @Value("${popeye.report.prometheus-token}") String token,
            @Value("${popeye.report.prometheus-query}") String query) {
        this.http = http;
        this.url = url;
        this.token = token;
        this.query = query;
    }

    Table collect(Instant from, Instant to) throws IOException {
        if (url.isBlank() || url.equals("false") || query.isBlank()) {
            throw new IOException("Monitoring endpoint or query is missing");
        }
        BigDecimal begin = seconds(from);
        BigDecimal end = seconds(to);
        BigDecimal duration = end.subtract(begin);
        int count = duration.divide(BigDecimal.valueOf(60), 0, RoundingMode.CEILING).intValueExact();
        BigDecimal step = duration.divide(BigDecimal.valueOf(count), 3, RoundingMode.DOWN).max(ONE_MILLISECOND);
        BigDecimal first = count == 1 ? end : begin.add(step);
        BigDecimal last = first.add(step.multiply(BigDecimal.valueOf(count - 1)));
        String expression = query.replace("%WINDOW%", step.movePointRight(3).toBigIntegerExact() + "ms");
        String form = "query=" + URLEncoder.encode(expression, StandardCharsets.UTF_8)
                + "&start=" + first.toPlainString() + "&end=" + last.toPlainString() + "&step=" + step.toPlainString();

        try {
            JsonNode response = http.post(url, token, "application/x-www-form-urlencoded", form, Duration.ofSeconds(8));
            JsonNode data = response.path("data");
            if (!"success".equals(response.path("status").asString("")) || !data.path("result").isArray()
                    || !"matrix".equals(data.path("resultType").asString(""))) {
                throw new IOException("Invalid monitoring response");
            }
            List<Row> rows = rows(from, to, count, step);
            boolean found = false;
            for (JsonNode series : data.path("result")) {
                found |= readSeries(series, rows, first, step);
            }
            return new Table(found ? rows : List.of());
        } catch (JacksonException | IllegalArgumentException exception) {
            throw new IOException("Invalid monitoring response", exception);
        }
    }

    private static List<Row> rows(Instant from, Instant to, int count, BigDecimal step) {
        List<Row> rows = new ArrayList<>(count);
        Instant start = from;
        for (int index = 0; index < count; index++) {
            Instant end = index + 1 == count ? to : start.plusMillis(step.movePointRight(3).longValueExact());
            Map<String, BigDecimal> values = new LinkedHashMap<>();
            METRICS.forEach(metric -> values.put(metric, null));
            rows.add(new Row(format(start), format(end), values));
            start = end;
        }
        return rows;
    }

    private static boolean readSeries(JsonNode series, List<Row> rows, BigDecimal first, BigDecimal step)
            throws IOException {
        String metric = series.path("metric").path("report_metric").asString("");
        if (!METRICS.contains(metric) || !series.path("values").isArray()) {
            throw new IOException("Monitoring series must use a supported report_metric label");
        }
        boolean found = false;
        for (JsonNode sample : series.path("values")) {
            if (!sample.isArray() || sample.size() != 2 || !sample.get(0).isNumber() || !sample.get(1).isString()) {
                throw new IOException("Invalid monitoring sample");
            }
            String value = sample.get(1).asString();
            if (value.equals("NaN") || value.equals("+Inf") || value.equals("-Inf")) continue;
            BigDecimal offset = sample.get(0).decimalValue().subtract(first);
            int index = offset.divide(step, 0, RoundingMode.HALF_UP).intValueExact();
            if (index < 0 || index >= rows.size()
                    || offset.subtract(step.multiply(BigDecimal.valueOf(index))).abs().compareTo(ONE_MILLISECOND) > 0) {
                throw new IOException("Monitoring sample falls outside the requested buckets");
            }
            if (rows.get(index).values().put(metric, new BigDecimal(value)) != null) {
                throw new IOException("Monitoring query returned duplicate values for a metric and bucket");
            }
            found = true;
        }
        return found;
    }

    private static BigDecimal seconds(Instant instant) {
        return BigDecimal.valueOf(instant.getEpochSecond()).add(BigDecimal.valueOf(instant.getNano(), 9));
    }

    private static String format(Instant instant) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(SEOUL));
    }

    record Table(List<Row> rows) {}
    record Row(String from, String to, Map<String, BigDecimal> values) {}
}
