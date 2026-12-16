package com.popeye.queue.contract;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.*;

/** G=4, C=2 distinguishes the per-popup limit from the global limit. */
@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=4"})
@AutoConfigureMockMvc
class QueuePerPopupLimitIntegrationTests extends QueueWorkflowSupport {
    @Test void popupLimitIsRespectedWhileOtherPopupsUseRemainingGlobalCapacity() throws Exception {
        // Given
        assertEquals("4", context.getEnvironment().getProperty("popeye.queue.global-capacity"));
        long secondPopup = popup(NOW.minusSeconds(1), NOW.plusSeconds(86400), "ENABLED", 0);
        ticket(member); ticket(other); long third = user(); ticket(third);
        long fourth = user(); long fifth = user(); issued(fourth, secondPopup); issued(fifth, secondPopup);
        // When
        tick(); tick();
        // Then
        state(member, popup, "QUEUE_READY"); state(other, popup, "QUEUE_READY"); state(third, popup, "QUEUE_WAITING");
        state(fourth, secondPopup, "QUEUE_READY"); state(fifth, secondPopup, "QUEUE_READY");
    }
}
