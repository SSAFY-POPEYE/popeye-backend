package com.popeye.queue;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import com.popeye.auth.InternalServiceSecurity;
import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@EnableConfigurationProperties(CoreQueueClient.CoreClientSettings.class)
public class CoreQueueClient implements io.micrometer.core.instrument.binder.MeterBinder {
    private final org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager connections;
    @Override public void bindTo(io.micrometer.core.instrument.MeterRegistry meters) {
        meters.gauge("popeye.queue.pool.waiting", connections, pool -> pool.getTotalStats().getPending());
    }
    private static final JsonMapper JSON = new JsonMapper();
    private final RestClient client;
    private final CloseableHttpClient httpClient;
    private final boolean configured;

    public CoreQueueClient(QueueSettings settings) {
        this(settings, new CoreClientSettings(null, null, null, null, null));
    }

    @Autowired
    public CoreQueueClient(QueueSettings settings, CoreClientSettings pool) {
        configured = settings.coreBaseUrl() != null && !settings.coreBaseUrl().isBlank()
                && settings.internalSecret() != null && !settings.internalSecret().isBlank();
        connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(pool.maxConnectionsPerRoute())
                .setMaxConnPerRoute(pool.maxConnectionsPerRoute())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(pool.connectTimeout().toMillis()))
                        .setSocketTimeout(Timeout.ofMilliseconds(pool.responseTimeout().toMillis()))
                        .build())
                .build();
        httpClient = HttpClients.custom()
                .setConnectionManager(connections)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(pool.connectionRequestTimeout().toMillis()))
                        .setResponseTimeout(Timeout.ofMilliseconds(pool.responseTimeout().toMillis()))
                        .build())
                .disableAutomaticRetries()
                .evictExpiredConnections()
                .evictIdleConnections(TimeValue.ofMilliseconds(pool.idleTimeout().toMillis()))
                .build();
        var factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        client = RestClient.builder().requestFactory(factory)
                .baseUrl(configured ? settings.coreBaseUrl() : "http://127.0.0.1")
                .defaultHeader(InternalServiceSecurity.HEADER, settings.internalSecret() == null ? "" : settings.internalSecret()).build();
    }

    @PreDestroy
    public void close() throws IOException {
        httpClient.close();
    }

    @ConfigurationProperties("popeye.queue.core-client")
    public record CoreClientSettings(Integer maxConnectionsPerRoute, Duration connectionRequestTimeout,
                                     Duration connectTimeout, Duration responseTimeout, Duration idleTimeout) {
        public CoreClientSettings {
            maxConnectionsPerRoute = maxConnectionsPerRoute == null ? 200 : maxConnectionsPerRoute;
            connectionRequestTimeout = connectionRequestTimeout == null ? Duration.ofSeconds(1) : connectionRequestTimeout;
            connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
            responseTimeout = responseTimeout == null ? Duration.ofSeconds(3) : responseTimeout;
            idleTimeout = idleTimeout == null ? Duration.ofSeconds(10) : idleTimeout;
            if (maxConnectionsPerRoute < 1) throw new IllegalArgumentException("Core connection limit must be positive");
            for (var timeout : new Duration[]{connectionRequestTimeout, connectTimeout, responseTimeout, idleTimeout}) {
                if (timeout.isNegative() || timeout.isZero() || timeout.toMillis() < 1) {
                    throw new IllegalArgumentException("Core client timeouts require at least one millisecond");
                }
            }
        }
    }

    public JsonNode context(long member, long popup) {
        return get("/internal/queue/context?memberId=" + member + "&popupId=" + popup);
    }
    public JsonNode context(long popup) {
        return get("/internal/queue/context?popupId=" + popup);
    }
    public JsonNode control() { return get("/internal/queue/control"); }
    public JsonNode post(String operation, Object body) {
        if (!configured) throw QueueFailure.busy();
        try {
            var response = client.post().uri("/internal/queue/" + operation)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(JSON.writeValueAsString(body)).retrieve().body(String.class);
            return response == null || response.isBlank() ? JSON.nullNode() : JSON.readTree(response);
        } catch (Exception error) { throw QueueFailure.busy(error); }
    }
    public void pause(String generation) {
        try { post("pause", Map.of("generation", generation)); }
        catch (QueueFailure ignored) { /* Redis marker remains fenced; a failed pause never reopens admission. */ }
    }
    private JsonNode get(String path) {
        if (!configured) throw QueueFailure.busy();
        try { return JSON.readTree(client.get().uri(path).retrieve().body(String.class)); }
        catch (Exception error) { throw QueueFailure.busy(error); }
    }
}
