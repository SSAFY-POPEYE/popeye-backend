package com.popeye.backend.common;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;

import static org.assertj.core.api.Assertions.assertThat;

// actuator-test turns metric export off in tests by default; this test checks the export itself.
// The metrics-enabled context differs from the shared one, so close it to free its DB connections.
@AutoConfigureMetrics
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrometheusMetricsTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private StringRedisTemplate redis;

    @Test
    @DisplayName("JWT 없이 Prometheus 지표를 받으면 API 요청 히스토그램에 경로·상태·앱 라벨이 붙는다")
    void exposesRequestHistogramWithoutAuthentication() throws Exception {
        // Given
        assertThat(get("/api/server-time").statusCode()).isEqualTo(200);

        // When
        var response = get("/actuator/prometheus");

        // Then
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body().lines())
                .anyMatch(line -> line.startsWith("http_server_requests_seconds_bucket{")
                        && line.contains("application=\"popeye-backend\"")
                        && line.contains("uri=\"/api/server-time\"")
                        && line.contains("status=\"200\"")
                        && line.contains("le=\""));
    }

    @Test
    @DisplayName("Prometheus 지표에 DB 연결 대기와 Redis 명령 지연이 포함된다")
    void exposesDatabasePoolAndRedisLatency() throws Exception {
        // Given
        redis.hasKey("popeye:metrics-test");

        // When
        var body = get("/actuator/prometheus").body();

        // Then
        assertThat(body).contains("hikaricp_connections_pending{");
        assertThat(body).contains("lettuce_seconds_count{");
    }

    @Test
    @DisplayName("health와 prometheus 외의 actuator 엔드포인트는 노출하지 않는다")
    void keepsOtherActuatorEndpointsHidden() throws Exception {
        for (String path : new String[] {"/actuator/env", "/actuator/beans", "/actuator/metrics"}) {
            assertThat(get(path).statusCode()).as(path).isNotEqualTo(200);
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
