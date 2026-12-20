package com.popeye.backend.report;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class AdminReportHttp {
    static final JsonMapper JSON = new JsonMapper();

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    JsonNode post(String url, String token, String contentType, String content, Duration timeout) throws IOException {
        if (timeout.isNegative() || timeout.isZero()) throw new IOException("Upstream deadline exceeded");
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(content));
        if (!token.isBlank()) builder.header("Authorization", "Bearer " + token);
        var exchange = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
        try {
            HttpResponse<String> response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("Upstream response status " + response.statusCode());
            }
            return JSON.readTree(response.body());
        } catch (InterruptedException exception) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("Upstream request interrupted", exception);
        } catch (ExecutionException | TimeoutException exception) {
            exchange.cancel(true);
            throw new IOException("Upstream request failed", exception);
        }
    }
}
