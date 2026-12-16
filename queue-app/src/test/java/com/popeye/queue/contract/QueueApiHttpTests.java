package com.popeye.queue.contract;

import java.util.stream.Stream;

import com.popeye.queue.QueueApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real queue routing/security, no probe controllers. Missing endpoints must fail behavior assertions. */
@SpringBootTest(classes = QueueApplication.class, properties = {
        "spring.autoconfigure.exclude=" + QueueContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false", "popeye.queue.worker.enabled=false"})
@AutoConfigureMockMvc
class QueueApiHttpTests extends QueueContractSupport {
    @BeforeEach void resetClock() { CLOCK.set(NOW); }

    static Stream<Arguments> protectedRoutes() {
        return Stream.of(Arguments.of("GET", "/api/popups/1/me"),
                Arguments.of("POST", "/api/popups/1/queue/tickets"),
                Arguments.of("POST", "/api/popups/1/entry"),
                Arguments.of("POST", "/api/popups/1/entry/start"));
    }
    @ParameterizedTest @MethodSource("protectedRoutes")
    void missingJwtIsRejectedBeforeBusiness(String method, String path) throws Exception {
        // Given / When / Then
        error(mvc.perform(route(method, path)), 401, "UNAUTHORIZED");
    }
    @ParameterizedTest @MethodSource("protectedRoutes")
    void malformedJwtIsRejectedBeforeBusiness(String method, String path) throws Exception {
        // Given / When / Then
        error(mvc.perform(route(method, path).header("Authorization", "Bearer invalid")), 401, "UNAUTHORIZED");
    }
    @ParameterizedTest @MethodSource("protectedRoutes")
    void expiredJwtIsRejected(String method, String path) throws Exception {
        // Given
        String old = token(42); CLOCK.set(NOW.plusSeconds(3631));
        // When / Then
        error(mvc.perform(route(method, path).header("Authorization", "Bearer " + old)), 401, "UNAUTHORIZED");
    }
    static Stream<Arguments> invalidIds() {
        return Stream.of("0", "-1", "abc", "9223372036854775808").flatMap(id -> Stream.of(
                Arguments.of("GET", "/api/popups/" + id + "/me"),
                Arguments.of("POST", "/api/popups/" + id + "/queue/tickets"),
                Arguments.of("GET", "/api/popups/" + id + "/queue/status"),
                Arguments.of("POST", "/api/popups/" + id + "/entry"),
                Arguments.of("POST", "/api/popups/" + id + "/entry/start")));
    }
    @ParameterizedTest @MethodSource("invalidIds")
    void invalidPopupIdHasCommonValidationError(String method, String path) throws Exception {
        // Given / When / Then
        error(mvc.perform(route(method, path).header("Authorization", "Bearer " + token(42))
                .contentType("application/json").content("{}")), 400, "VALIDATION_FAILED");
    }
    static Stream<Arguments> invalidBodies() {
        return Stream.of(Arguments.of("entry", "{}", "ticketId"),
                Arguments.of("entry", "{\"ticketId\":null}", "ticketId"),
                Arguments.of("entry", "{\"ticketId\":\"\"}", "ticketId"),
                Arguments.of("entry", "{\"ticketId\":\"   \"}", "ticketId"),
                Arguments.of("entry", "{\"ticketId\":42}", "ticketId"),
                Arguments.of("queue/tickets", "{\"requeueFromTicketId\":\"\"}", "requeueFromTicketId"),
                Arguments.of("queue/tickets", "{\"requeueFromTicketId\":false}", "requeueFromTicketId"));
    }
    @ParameterizedTest @MethodSource("invalidBodies")
    void invalidBodyUsesCommonFieldErrors(String suffix, String body, String field) throws Exception {
        // Given / When / Then: validate field types without coercion before querying popup state.
        var result = mvc.perform(route("POST", "/api/popups/1/" + suffix).header("Authorization", "Bearer " + token(42))
                .contentType("application/json").content(body));
        error(result, 400, "VALIDATION_FAILED");
        var errors = JSON.readTree(result.andReturn().getResponse().getContentAsString()).path("fieldErrors");
        org.junit.jupiter.api.Assertions.assertTrue(java.util.stream.StreamSupport.stream(errors.spliterator(), false)
                .anyMatch(item -> field.equals(item.path("field").asString()) && !item.path("reason").asString().isBlank()));
    }
}
