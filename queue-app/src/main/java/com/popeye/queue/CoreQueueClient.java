package com.popeye.queue;

import java.time.Duration;
import java.util.Map;

import com.popeye.auth.InternalServiceSecurity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class CoreQueueClient {
    private static final JsonMapper JSON = new JsonMapper();
    private final RestClient client;
    private final boolean configured;

    public CoreQueueClient(QueueSettings settings) {
        configured = settings.coreBaseUrl() != null && !settings.coreBaseUrl().isBlank()
                && settings.internalSecret() != null && !settings.internalSecret().isBlank();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2)); factory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().requestFactory(factory)
                .baseUrl(configured ? settings.coreBaseUrl() : "http://127.0.0.1")
                .defaultHeader(InternalServiceSecurity.HEADER, settings.internalSecret() == null ? "" : settings.internalSecret()).build();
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
