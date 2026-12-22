package com.popeye.queue;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.popeye.auth.InternalServiceSecurity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** #83: observe the real CoreQueueClient wire request, with Redis isolated for this unit test. */
class QueueContextRequestTests {
    private static final Instant NOW = Instant.parse("2030-06-01T00:00:00Z");
    private static final long MEMBER = 42;
    private static final long POPUP = 73;
    private static final String SECRET = "context-request-test-only";
    private static final String TICKET = "f9018f8b-d357-425f-a33a-08abdc202ae6";
    private static final JsonMapper JSON = new JsonMapper();
    private final List<URI> contexts = new CopyOnWriteArrayList<>();
    private final List<String> secrets = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private QueueStore store;
    private QueueService service;
    private boolean reserved;

    @BeforeEach void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/queue/context", exchange -> {
            contexts.add(exchange.getRequestURI());
            secrets.add(exchange.getRequestHeaders().getFirst(InternalServiceSecurity.HEADER));
            var body = JSON.createObjectNode();
            body.putObject("control").put("generation", "generation-83").put("running", true);
            body.putObject("popup").put("popupId", Long.toString(POPUP)).put("visible", true)
                    .put("opensAt", NOW.minusSeconds(1).toString()).put("endsAt", NOW.plusSeconds(86400).toString());
            if (reserved) body.putObject("reservation").put("reservationId", "91").put("ticketId", TICKET);
            else body.putNull("reservation");
            byte[] bytes = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.createContext("/internal/queue/claims", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = "{\"claimId\":\"claim-83\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        var settings = new QueueSettings("http://127.0.0.1:" + server.getAddress().getPort(), SECRET,
                2, 2, 2, null, null, null, null, null, false);
        store = mock(QueueStore.class);
        when(store.execute(anyString(), anyString(), anyLong(), anyLong(), any(), anyMap())).thenAnswer(invocation -> {
            String action = invocation.getArgument(1);
            if (action.equals("snapshot")) return JSON.readTree("{\"number\":0,\"observedSec\":" + NOW.getEpochSecond() + ",\"observedNano\":0}");
            var result = JSON.createObjectNode().put("status", action.equals("issue") ? 201 : 200)
                    .put("code", action.equals("issue") ? "QUEUE_WAITING" : "ENTRY_GRANTED");
            result.putObject("ticket").put("id", TICKET).put("number", 1).put("issueSec", NOW.getEpochSecond())
                    .put("issueNano", 0).put("entryId", "entry-83").put("token", "entry-token-83")
                    .put("enterSec", NOW.getEpochSecond()).put("enterNano", 0)
                    .put("autoSec", NOW.plusSeconds(60).getEpochSecond()).put("startSec", NOW.getEpochSecond())
                    .put("startNano", 0).put("expireSec", NOW.plusSeconds(300).getEpochSecond());
            return result;
        });
        service = new QueueService(new CoreQueueClient(settings), store, Clock.fixed(NOW, ZoneOffset.UTC), settings);
    }

    @AfterEach void tearDown() { if (server != null) server.stop(0); }

    @ParameterizedTest @ValueSource(strings = {"snapshot", "start", "verify", "begin"})
    void requestsUnusedReservationContextWithoutMemberExactlyOnce(String operation) {
        // Given / When
        call(operation);
        // Then: omit the parameter entirely, including the old memberId=0 snapshot request.
        assertEquals(1, contexts.size());
        assertEquals("/internal/queue/context", contexts.getFirst().getPath());
        assertEquals(Map.of("popupId", Long.toString(POPUP)), parameters(contexts.getFirst()));
        assertEquals(List.of(SECRET), secrets);
        verify(store).execute(eq("generation-83"), eq(operation), eq(operation.equals("snapshot") ? 0L : MEMBER),
                eq(POPUP), eq(NOW), anyMap());
    }

    @ParameterizedTest @ValueSource(strings = {"me", "issue", "enter"})
    void requestsMemberReservationContextExactlyOnceWhereRequired(String operation) {
        // Given / When
        call(operation);
        // Then
        assertEquals(1, contexts.size());
        assertEquals(Map.of("memberId", Long.toString(MEMBER), "popupId", Long.toString(POPUP)), parameters(contexts.getFirst()));
        assertEquals(List.of(SECRET), secrets);
    }

    @ParameterizedTest @ValueSource(strings = {"me", "issue", "enter"})
    void confirmedReservationStillTakesPrecedenceOverQueueState(String operation) {
        // Given
        reserved = true;
        // When / Then
        if (operation.equals("issue")) {
            var error = assertThrows(QueueFailure.class, () -> call(operation));
            assertEquals(409, error.status); assertEquals("ALREADY_RESERVED", error.code);
        } else {
            QueueService.Reply reply = operation.equals("me") ? service.me(MEMBER, POPUP) : service.enter(MEMBER, POPUP, TICKET);
            assertEquals("RESERVATION_CONFIRMED", reply.code());
            assertEquals("91", JSON.valueToTree(reply.data()).path("reservationId").asString());
        }
        assertEquals(1, contexts.size());
        verifyNoInteractions(store);
    }

    private void call(String operation) {
        switch (operation) {
            case "snapshot" -> service.snapshot(POPUP);
            case "start" -> service.start(MEMBER, POPUP, "entry-token-83");
            case "verify" -> service.verify(MEMBER, POPUP, "entry-token-83");
            case "begin" -> service.begin(MEMBER, POPUP, "entry-token-83", "request-key-83", NOW);
            case "me" -> service.me(MEMBER, POPUP);
            case "issue" -> service.issue(MEMBER, POPUP, null);
            case "enter" -> service.enter(MEMBER, POPUP, TICKET);
            default -> throw new IllegalArgumentException(operation);
        }
    }

    private static Map<String, String> parameters(URI uri) {
        var values = new java.util.LinkedHashMap<String, String>();
        for (String pair : uri.getRawQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            assertNull(values.put(parts[0], parts[1]), "Duplicate query parameter");
        }
        return values;
    }
}
