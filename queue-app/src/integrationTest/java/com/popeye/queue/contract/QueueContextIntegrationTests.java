package com.popeye.queue.contract;

import java.util.Map;
import java.util.UUID;

import com.popeye.auth.InternalServiceSecurity;
import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.*;

/** #83: real core HTTP/Flyway/MySQL verification of the optional-member context contract. */
@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false", "popeye.queue.global-capacity=2"})
@AutoConfigureMockMvc
class QueueContextIntegrationTests extends QueueWorkflowSupport {
    @Test void contextWithoutMemberDoesNotReturnAnExistingMembersReservation() throws Exception {
        // Given: a committed reservation actually exists in the real database.
        reserve(member, popup, UUID.randomUUID().toString());
        // When
        var response = core("GET", "/internal/queue/context?popupId=" + popup, 0,
                Map.of(InternalServiceSecurity.HEADER, "queue-contract-test-only"), null);
        // Then
        assertEquals(200, response.statusCode(), response.body());
        var data = JSON.readTree(response.body());
        assertTrue(data.path("control").path("running").asBoolean());
        assertFalse(data.path("control").path("generation").asString().isBlank());
        assertEquals(Long.toString(popup), data.path("popup").path("popupId").asString());
        assertTrue(data.has("reservation")); assertTrue(data.path("reservation").isNull());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void contextWithMemberReturnsOnlyThatMembersReservation(boolean reserved) throws Exception {
        // Given: another member's reservation must never be returned for the requested member.
        reserve(other, popup, UUID.randomUUID().toString());
        String ticket = UUID.randomUUID().toString();
        Long reservation = reserved ? reserve(member, popup, ticket) : null;
        // When
        var response = core("GET", "/internal/queue/context?popupId=" + popup + "&memberId=" + member, 0,
                Map.of(InternalServiceSecurity.HEADER, "queue-contract-test-only"), null);
        // Then
        assertEquals(200, response.statusCode(), response.body());
        var data = JSON.readTree(response.body());
        assertEquals(Long.toString(popup), data.path("popup").path("popupId").asString());
        if (reserved) {
            assertEquals(Long.toString(reservation), data.path("reservation").path("reservationId").asString());
            assertEquals(ticket, data.path("reservation").path("ticketId").asString());
        } else assertTrue(data.path("reservation").isNull());
    }
    @Test void popupAndOutboxShareCommitAndRollback() throws Exception {
        var repo = core.getBean(com.popeye.backend.popup.repository.PopupCreateRepository.class);
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                core.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        var date = java.time.LocalDate.parse("2030-06-01");
        var request = new com.popeye.backend.popup.dto.PopupCreateRequest("Test", "Seoul", "Fixture",
                date, date.plusDays(1), NOW, 1, java.util.List.of());
        for (boolean rollback : new boolean[]{true, false}) {
            long id = tx.execute(status -> {
                long created = repo.insert(owner, request);
                if (rollback) status.setRollbackOnly();
                return created;
            });
            assertEquals(rollback ? 0 : 1, scalar("SELECT COUNT(*) FROM queue_outbox WHERE popup_id=? AND delivered_at IS NULL", id));
        }
    }
}
