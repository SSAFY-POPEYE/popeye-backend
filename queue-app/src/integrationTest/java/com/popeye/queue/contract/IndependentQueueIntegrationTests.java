package com.popeye.queue.contract;

import java.util.Map;
import java.util.UUID;

import com.popeye.auth.InternalServiceSecurity;
import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.global-capacity=2",
        "popeye.queue.independent=true"})
@AutoConfigureMockMvc
class IndependentQueueIntegrationTests extends QueueWorkflowSupport {
    private static final String PREFIX = "{popeye-queue}:";
    @Override boolean independent() { return true; }

    private String operator(String action, String generation) throws Exception {
        var response = core("POST", "/internal/queue/" + action, 0,
                Map.of(InternalServiceSecurity.HEADER, "queue-contract-test-only", "Content-Type", "application/json"),
                JSON.writeValueAsString(Map.of("generation", generation)));
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private String prepare() throws Exception {
        return JSON.readTree(operator("recover", "")).path("generation").asString();
    }

    @Test void stagesEmptyIndexThenCatchesUpBeforeExplicitActivation() throws Exception {
        String generation = prepare();
        String index = PREFIX + generation + ":reserved:" + popup;
        assertEquals(generation, servers().redis("HGET", index, "_ready"));
        assertNull(servers().redis("GET", PREFIX + "generation"));
        long reservation = reserve(member, popup, UUID.randomUUID().toString());
        operator("activate", generation);
        assertEquals(Long.toString(reservation), servers().redis("HGET", index, Long.toString(member)));
        assertEquals(generation, servers().redis("GET", PREFIX + "generation"));
        operator("pause", generation);
        assertNull(servers().redis("GET", PREFIX + "generation"));
    }
}
