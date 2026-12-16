package com.popeye.queue.contract;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class QueueMultiInstanceIntegrationTests extends QueueWorkflowSupport {
    @Test void twoIndependentAppsShareTicketIdentityAndCannotDoubleCallOrOverAdmit() throws Exception {
        // Given: a second production application context with its own HTTP server and the same real Redis.
        try (var second = new SpringApplicationBuilder(QueueApplication.class)
                .initializers(application -> application.addBeanFactoryPostProcessor(factory ->
                        factory.registerSingleton("applicationClock", CLOCK)))
                .run("--server.port=0", "--spring.autoconfigure.exclude=" + EXCLUDE_DB,
                        "--popeye.auth.public-key-path=" + KEY_DIRECTORY.resolve("public.pem"),
                        "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=" + servers().redisPort,
                        "--management.health.redis.enabled=false", "--popeye.queue.worker.enabled=false",
                        "--popeye.queue.core-base-url=http://127.0.0.1:" + servers().corePort,
                        "--popeye.queue.internal-secret=queue-contract-test-only",
                        "--popeye.queue.global-capacity=2", "--popeye.queue.popup-capacity=2",
                        "--popeye.queue.call-batch-size=2", "--popeye.queue.worker.interval=1s",
                        "--popeye.queue.call-grace=180s", "--popeye.queue.auto-start-delay=60s",
                        "--popeye.queue.booking-duration=300s", "--popeye.queue.history-retention-after-close=24h")) {
            int port = ((WebServerApplicationContext) second).getWebServer().getPort();
            var client = HttpClient.newHttpClient(); var index = new AtomicInteger();
            // When: half the issuance requests reach each independent app.
            var responses = concurrently(12, () -> {
                if (index.getAndIncrement() % 2 == 0) {
                    var result = issue(member, popup).andReturn();
                    assertTrue(java.util.List.of(200, 201).contains(result.getResponse().getStatus()));
                    return JSON.readTree(result.getResponse().getContentAsString());
                }
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/popups/" + popup + "/queue/tickets"))
                        .timeout(java.time.Duration.ofSeconds(5)).header("Authorization", "Bearer " + token(member))
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertTrue(java.util.List.of(200, 201).contains(response.statusCode()));
                return JSON.readTree(response.body());
            });
            // Then
            var ids = new HashSet<String>();
            for (var response : responses) ids.add(response.path("data").path("ticket").path("ticketId").asString());
            assertEquals(1, ids.size());
            assertEquals(2, issued(other, popup).path("ticket").path("number").asLong());
            long waiting = user(); ticket(waiting);
            var worker = second.getBean("queueAdmissionWorker");
            concurrently(8, () -> { if (index.getAndIncrement() % 2 == 0) tick(); else worker.getClass().getMethod("runOnce").invoke(worker); return true; });
            state(member, popup, "QUEUE_READY"); state(other, popup, "QUEUE_READY"); state(waiting, popup, "QUEUE_WAITING");
        }
    }
}
