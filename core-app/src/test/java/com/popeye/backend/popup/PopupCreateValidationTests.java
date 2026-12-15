package com.popeye.backend.popup;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import com.popeye.backend.popup.repository.PopupCreateRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.hamcrest.Matchers.hasItem;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.autoconfigure.exclude=" + PopupCreateContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false"})
@AutoConfigureMockMvc
class PopupCreateValidationTests extends PopupCreateContractSupport {
    @MockitoBean JdbcClient jdbc;
    @MockitoBean PopupCreateRepository creationRepository;

    @BeforeEach
    void noExistingCreation() {
        // Replay lookup precedes current-time validation so successful retries never expire.
        // This suite has no database; represent an existing member with no prior request.
        org.mockito.Mockito.when(creationRepository.lockOwner(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        org.mockito.Mockito.when(creationRepository.findReplay(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any())).thenReturn(java.util.Optional.empty());
    }

    static Stream<Arguments> invalidFields() {
        var cases = new ArrayList<Arguments>();
        for (String field : List.of("name", "location", "description", "operationStartDate", "operationEndDate",
                "bookingOpensAt", "maxCompanions", "timeSlots")) cases.add(Arguments.of(field, null));
        for (String field : List.of("name", "location", "description")) {
            for (Object value : List.of("", " \n\t ", 123, true, List.of(), Map.of()))
                cases.add(Arguments.of(field, value));
        }
        cases.add(Arguments.of("name", "x".repeat(201)));
        cases.add(Arguments.of("location", "x".repeat(256)));
        cases.add(Arguments.of("description", "x".repeat(10001)));
        for (Object value : List.of(-1, 11, 1.0, 1.5, "2", true, 2147483648L))
            cases.add(Arguments.of("maxCompanions", value));
        cases.add(Arguments.of("operationStartDate", "2030-02-30"));
        cases.add(Arguments.of("operationStartDate", "2030-06-05"));
        cases.add(Arguments.of("operationEndDate", "2030-06-02"));
        cases.add(Arguments.of("operationStartDate", "2030-06-03T00:00:00+09:00"));
        cases.add(Arguments.of("operationEndDate", 20300604));
        for (Object value : List.of("2030-06-02T09:00:00", "not-a-time", 123,
                "2030-06-01T09:00:00+09:00", "2030-06-01T08:59:59+09:00",
                "2030-06-03T10:00:00+09:00", "2030-06-03T10:01:00+09:00"))
            cases.add(Arguments.of("bookingOpensAt", value));
        cases.add(Arguments.of("timeSlots", List.of()));
        cases.add(Arguments.of("timeSlots", Map.of()));
        cases.add(Arguments.of("timeSlots", "[]"));
        cases.add(Arguments.of("timeSlots", Arrays.asList((Object) null)));
        cases.add(Arguments.of("timeSlots", List.of("invalid")));
        var tooManySlots = new ArrayList<Map<String, Object>>();
        var start = java.time.OffsetDateTime.parse("2030-06-03T00:00:00+09:00");
        for (int i = 0; i < 501; i++)
            tooManySlots.add(slot(start.plusMinutes(i).toString(), start.plusMinutes(i + 1).toString(), 1));
        cases.add(Arguments.of("timeSlots", tooManySlots));
        for (String field : List.of("ownerId", "visibility", "bookedCount", "place", "startDate", "endDate", "openAt"))
            cases.add(Arguments.of(field, "client-supplied"));
        return cases.stream();
    }

    @ParameterizedTest(name = "invalid {0}: {index}") @MethodSource("invalidFields")
    void rejectsInvalidTopLevelValues(String field, Object value) throws Exception {
        // Given
        var body = validBody();
        body.put(field, value);
        // When / Then
        create(42, UUID.randomUUID().toString(), body)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)));
    }

    @ParameterizedTest @ValueSource(strings = {"name", "location", "description", "operationStartDate",
            "operationEndDate", "bookingOpensAt", "maxCompanions", "timeSlots"})
    void rejectsMissingRequiredFields(String field) throws Exception {
        // Given
        var body = validBody();
        body.remove(field);
        // When / Then
        create(42, UUID.randomUUID().toString(), body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)));
    }

    static Stream<Arguments> invalidSlotFields() {
        var cases = new ArrayList<Arguments>();
        for (String field : List.of("startsAt", "endsAt", "capacity")) cases.add(Arguments.of(field, null));
        for (Object value : List.of(0, -1, 10001, 1.0, 1.5, "50", true, 2147483648L))
            cases.add(Arguments.of("capacity", value));
        for (String field : List.of("startsAt", "endsAt")) {
            for (Object value : List.of("invalid", "2030-06-03T10:00:00", 123,
                    "2030-06-03T10:00:01+09:00", "2030-06-03T10:00:00.000001+09:00"))
                cases.add(Arguments.of(field, value));
        }
        cases.add(Arguments.of("startsAt", "2030-06-02T10:00:00+09:00"));
        cases.add(Arguments.of("endsAt", "2030-06-05T10:00:00+09:00"));
        cases.add(Arguments.of("startsAt", "2030-06-03T11:00:00+09:00"));
        cases.add(Arguments.of("endsAt", "2030-06-03T09:00:00+09:00"));
        cases.add(Arguments.of("endsAt", "2030-06-05T00:30:00+09:00"));
        for (String field : List.of("date", "startTime", "endTime", "bookedCount"))
            cases.add(Arguments.of(field, "client-supplied"));
        return cases.stream();
    }

    @ParameterizedTest(name = "slot field {0}: {index}") @MethodSource("invalidSlotFields")
    void reportsOriginalNestedFieldIndex(String field, Object value) throws Exception {
        // Given: the second input is earlier, so sorting would change its index.
        var body = validBody();
        java.util.Collections.reverse(slots(body));
        slots(body).get(1).put(field, value);
        // When / Then
        create(42, UUID.randomUUID().toString(), body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("timeSlots[1]." + field)));
    }

    @ParameterizedTest @ValueSource(strings = {"startsAt", "endsAt", "capacity"})
    void rejectsMissingSlotFields(String field) throws Exception {
        // Given
        var body = validBody();
        slots(body).get(0).remove(field);
        // When / Then
        create(42, UUID.randomUUID().toString(), body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("timeSlots[0]." + field)));
    }

    @ParameterizedTest @ValueSource(strings = {"10:00", "10:30", "09:30"})
    void rejectsDuplicatePartialAndContainingOverlaps(String start) throws Exception {
        // Given
        var body = validBody();
        body.put("timeSlots", List.of(slot("2030-06-03T10:00:00+09:00", "2030-06-03T11:00:00+09:00", 1),
                slot("2030-06-03T" + start + ":00+09:00",
                        start.equals("10:00") ? "2030-06-03T11:00:00+09:00" : "2030-06-03T11:30:00+09:00", 1)));
        // When / Then
        create(42, UUID.randomUUID().toString(), body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("timeSlots[1].startsAt")));
    }

    @ParameterizedTest @ValueSource(strings = {"", " ", "not-uuid", "1-1-1-1-1"})
    void rejectsInvalidIdempotencyKeys(String key) throws Exception {
        // Given / When / Then
        create(42, key, validBody()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("Idempotency-Key")));
    }

    @Test
    void rejectsMissingIdempotencyKey() throws Exception {
        // Given / When / Then
        mvc.perform(post("/api/host/popups").header("Authorization", "Bearer " + token(42))
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(validBody())))
                .andDo(PopupCreateContractSupport::assertCommonResponse)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @ParameterizedTest @ValueSource(strings = {"same", "different"})
    void rejectsMultipleIdempotencyHeaderValuesBeforeCreatingAnything(String kind) throws Exception {
        // Given
        String first = UUID.randomUUID().toString();
        String second = kind.equals("same") ? first : UUID.randomUUID().toString();
        // When / Then
        mvc.perform(post("/api/host/popups").header("Authorization", "Bearer " + token(42))
                        .header("Idempotency-Key", first, second).contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(validBody())))
                .andDo(PopupCreateContractSupport::assertCommonResponse)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("Idempotency-Key")));
        verifyNoInteractions(jdbc, creationRepository);
    }

    @ParameterizedTest @ValueSource(strings = {"{", "[]", "null", "", "123"})
    void rejectsMalformedOrNonobjectBodies(String body) throws Exception {
        // Given / When / Then
        mvc.perform(post("/api/host/popups").header("Authorization", "Bearer " + token(42))
                        .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andDo(PopupCreateContractSupport::assertCommonResponse)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isArray());
    }

    @Test
    void reportsMultipleIndependentErrorsTogether() throws Exception {
        // Given
        var body = validBody();
        body.put("name", " ");
        body.put("maxCompanions", -1);
        slots(body).get(1).put("capacity", 0);
        // When / Then
        create(42, UUID.randomUUID().toString(), body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("name")))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("maxCompanions")))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("timeSlots[1].capacity")));
    }

    @Test
    void openingMustPrecedeEarliestSlotEvenWhenInputIsUnsorted() throws Exception {
        // Given: before the first input (June 4), but after the actual earliest slot (June 3).
        var body = validBody();
        java.util.Collections.reverse(slots(body));
        body.put("bookingOpensAt", "2030-06-03T11:30:00+09:00");
        // When / Then
        create(42, UUID.randomUUID().toString(), body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("bookingOpensAt")))
                .andExpect(result -> {
                    var json = JSON.readTree(result.getResponse().getContentAsString());
                    org.junit.jupiter.api.Assertions.assertFalse(json.get("message").asString().isBlank());
                    for (var error : json.get("fieldErrors"))
                        org.junit.jupiter.api.Assertions.assertFalse(error.get("reason").asString().isBlank());
                });
    }

    @Test
    void missingMemberUsesCommonUnauthorizedResponse() throws Exception {
        // Given
        org.mockito.Mockito.when(creationRepository.lockOwner(42L)).thenReturn(false);
        // When / Then
        create(42, UUID.randomUUID().toString(), validBody())
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("로그인이 필요하거나 인증 정보가 유효하지 않습니다."))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void databaseFailureUsesEmpty503WithRetryHeader() throws Exception {
        // Given
        org.mockito.Mockito.when(creationRepository.lockOwner(42L))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("injected failure"));
        // When / Then
        create(42, UUID.randomUUID().toString(), validBody())
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
    }

    @ParameterizedTest @ValueSource(strings = {"absent", "invalid", "expired"})
    void rejectsUnauthenticatedRequestsBeforeBodyValidationOrDatabaseAccess(String kind) throws Exception {
        // Given
        var request = post("/api/host/popups").contentType(MediaType.APPLICATION_JSON).content("{");
        if (!kind.equals("absent")) request.header("Authorization", "Bearer "
                + (kind.equals("invalid") ? "invalid" : token(42, NOW.minusSeconds(600))));
        // When / Then
        mvc.perform(request).andDo(PopupCreateContractSupport::assertCommonResponse)
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(jdbc, creationRepository);
    }
}
