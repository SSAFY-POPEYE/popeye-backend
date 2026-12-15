package com.popeye.backend.popup;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "management.health.redis.enabled=false")
@AutoConfigureMockMvc
@Transactional
class HostPopupListDatabaseTests extends HostPopupListDatabaseSupport {
    @Test
    void eachJwtMemberSeesOnlyTheirOwnItemsAndCountsAcrossSuccessiveRequests() throws Exception {
        // Given: another member has more and newer popups, to expose filtering after pagination.
        long mine = popup(owner);
        for (int i=0; i<4; i++) popup(other, "ENABLED", NOW.plusSeconds(60), NOW.plusSeconds(86400), NOW.plusSeconds(i+1));
        // When / Then
        var first = data(owner, 0, 1);
        assertEquals(List.of(Long.toString(mine)), ids(first));
        page(first, 0, 1, 1, 1, false);
        var second = data(other, 0, 1);
        page(second, 0, 1, 4, 4, true);
        assertFalse(ids(second).contains(Long.toString(mine)));
        assertEquals(ids(first), ids(data(owner, 0, 1)), "Authentication must not leak between requests");
    }

    @Test
    void emptyMemberGets200AndZeroStatisticsEvenWhenOtherMemberHasData() throws Exception {
        // Given
        popup(other);
        // When / Then
        var result = data(owner, 0, 20);
        assertEquals(List.of(), ids(result));
        page(result, 0, 20, 0, 0, false);
    }

    @ParameterizedTest @ValueSource(strings = {"ownerId", "memberId"})
    void unsupportedOwnerSelectorsCannotChangeAuthenticatedScope(String selector) throws Exception {
        // Given
        long mine = popup(owner);
        popup(other);
        // When
        var response = mvc.perform(listRequest(owner).param(selector, Long.toString(other))).andReturn().getResponse();
        // Then: unknown query rejection is not specified; either reject it or ignore it, never honor it.
        if (response.getStatus() == 400) {
            assertEquals("VALIDATION_FAILED", JSON.readTree(response.getContentAsString()).get("code").asString());
        } else {
            assertEquals(200, response.getStatus());
            var result = JSON.readTree(response.getContentAsString()).get("data");
            assertEquals(List.of(Long.toString(mine)), ids(result));
            page(result, 0, 20, 1, 1, false);
        }
    }

    @Test
    void exactItemContractUsesStringIdSeoulDatesAndDoesNotExposePrivateOrSlotData() throws Exception {
        // Given
        long id = popup(owner, "DISABLED", Instant.parse("2030-06-02T00:00:00Z"),
                Instant.parse("2030-06-04T15:00:00Z"), NOW);
        // When
        var item = data(owner, 0, 20).get("items").get(0);
        // Then
        assertEquals(8, item.size());
        assertEquals(Long.toString(id), item.get("popupId").asString());
        assertEquals("API16 Popup", item.get("name").asString());
        assertEquals("Seoul", item.get("location").asString());
        assertEquals("2030-05-30", item.get("operationStartDate").asString());
        assertEquals("2030-06-04", item.get("operationEndDate").asString());
        assertEquals("2030-06-02T09:00:00+09:00", item.get("bookingOpensAt").asString());
        assertEquals("UPCOMING", item.get("status").asString());
        assertEquals(NOW, java.time.OffsetDateTime.parse(item.path("createdAt").asString()).toInstant());
        for (String field : List.of("ownerId", "visibility", "description", "timeSlots", "capacity", "bookedCount", "idempotencyKey"))
            assertFalse(item.has(field));
    }

    @Test
    void newestCreationComesFirstAndSameTimestampBreaksTiesByDescendingId() throws Exception {
        // Given: neither ID order alone nor booking-opens order can produce the expected sequence.
        long one = popup(owner, "ENABLED", NOW.plusSeconds(300), NOW.plusSeconds(86400), NOW.minusSeconds(10));
        long two = popup(owner, "ENABLED", NOW.plusSeconds(60), NOW.plusSeconds(86400), NOW.minusSeconds(100));
        long three = popup(owner, "ENABLED", NOW.plusSeconds(600), NOW.plusSeconds(86400), NOW.minusSeconds(10));
        // When / Then
        var first = data(owner, 0, 2);
        var last = data(owner, 1, 2);
        assertEquals(List.of(Long.toString(three), Long.toString(one)), ids(first));
        assertEquals(List.of(Long.toString(two)), ids(last));
        page(first, 0, 2, 3, 2, true);
        page(last, 1, 2, 3, 2, false);
        assertEquals(ids(first), ids(data(owner, 0, 2)));
    }

    @Test
    void defaultsAndLastPageUseOnlyOwnTotalAndCorrectHasNext() throws Exception {
        // Given
        for (int i=0; i<21; i++) popup(owner);
        for (int i=0; i<7; i++) popup(other);
        // When
        var raw = mvc.perform(listRequest(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("HOST_POPUP_LIST")).andReturn();
        var first = JSON.readTree(raw.getResponse().getContentAsString()).get("data");
        var last = data(owner, 1, 20);
        var beyond = data(owner, 2, 20);
        // Then
        page(first, 0, 20, 21, 2, true); assertEquals(20, ids(first).size());
        page(last, 1, 20, 21, 2, false); assertEquals(1, ids(last).size());
        page(beyond, 2, 20, 21, 2, false); assertTrue(ids(beyond).isEmpty());
        assertFalse(ids(first).contains(ids(last).get(0)));
    }

    @ParameterizedTest @ValueSource(ints = {1, 100})
    void acceptsPageSizeBoundaries(int size) throws Exception {
        // Given
        popup(owner);
        // When / Then
        var result = data(owner, 0, size);
        page(result, 0, size, 1, 1, false);
        assertEquals(1, ids(result).size());
    }

    @Test
    void hugeValidPageDoesNotOverflowItsSqlOffsetOrReturn404() throws Exception {
        // Given
        popup(owner);
        // When / Then
        var result = data(owner, Integer.MAX_VALUE, 100);
        assertTrue(ids(result).isEmpty());
        page(result, Integer.MAX_VALUE, 100, 1, 1, false);
    }

    static Stream<Arguments> states() {
        return Stream.of("ENABLED", "DISABLED").flatMap(visibility -> Stream.of(
                Arguments.of(visibility, 1L, 259200L, 3600L, 7200L, 0, "UPCOMING"),
                Arguments.of(visibility, 0L, 259200L, 3600L, 7200L, 0, "OPEN"),
                Arguments.of(visibility, -1L, 259200L, 3600L, 7200L, 2, "SOLD_OUT"),
                Arguments.of(visibility, -1L, 259200L, 0L, 3600L, 0, "SOLD_OUT"),
                Arguments.of(visibility, -1L, 259200L, -3600L, 3600L, 0, "SOLD_OUT"),
                Arguments.of(visibility, -1L, 3600L, 1800L, 7200L, 0, "SOLD_OUT")));
    }

    @ParameterizedTest(name = "{0} {7} case {index}") @MethodSource("states")
    void hiddenAndPublicPopupsUseTheSameBookingStatuses(String visibility, long opens, long end,
            long start, long slotEnd, int booked, String expected) throws Exception {
        // Given
        long id = popup(owner, visibility, NOW.plusSeconds(opens), NOW.plusSeconds(end), NOW);
        slot(id, NOW.plusSeconds(start), NOW.plusSeconds(slotEnd), 2, booked);
        // When / Then
        var result = data(owner, 0, 20);
        page(result, 0, 20, 1, 1, false);
        assertEquals(expected, result.get("items").get(0).get("status").asString());
    }

    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void managementRetainsPopupsAcrossOperatingEndBoundary(long microseconds) throws Exception {
        // Given
        long id = popup(owner, "ENABLED", NOW.minusSeconds(3600), NOW.plus(microseconds, ChronoUnit.MICROS), NOW);
        // When / Then
        var response = list(owner, 0, 20).andExpect(status().isOk()).andReturn();
        var result = JSON.readTree(response.getResponse().getContentAsString()).path("data");
        assertEquals(List.of(Long.toString(id)), ids(result));
        page(result, 0, 20, 1, 1, false);
        assertEquals(microseconds <= 0 ? "ENDED" : "SOLD_OUT", result.path("items").get(0).path("status").asString());
    }

    @Test
    void noSlotsOrOnlyOtherPopupsCapacityDoesNotMakeMineOpen() throws Exception {
        // Given
        popup(owner, "ENABLED", NOW.minusSeconds(1), NOW.plusSeconds(86400), NOW);
        long foreign = popup(other, "ENABLED", NOW.minusSeconds(1), NOW.plusSeconds(86400), NOW);
        slot(foreign, NOW.plusSeconds(3600), NOW.plusSeconds(7200), 1, 0);
        // When / Then
        assertEquals("SOLD_OUT", data(owner, 0, 20).get("items").get(0).get("status").asString());
    }

    @Test
    void atLeastOneEligibleFutureSlotWithCapacityMakesPopupOpen() throws Exception {
        // Given: the first future slot is full and the second has capacity.
        long id = popup(owner, "ENABLED", NOW.minusSeconds(1), NOW.plusSeconds(86400), NOW);
        slot(id, NOW.plusSeconds(3600), NOW.plusSeconds(7200), 2, 2);
        slot(id, NOW.plusSeconds(7200), NOW.plusSeconds(10800), 2, 1);
        // When / Then
        assertEquals("OPEN", data(owner, 0, 20).get("items").get(0).get("status").asString());
    }

    @Test
    void managementIncludesHiddenAndPastPopupsWhilePublicApisContinueToHideThem() throws Exception {
        // Given
        long active = popup(owner);
        long hidden = popup(owner, "DISABLED", NOW.minusSeconds(1), NOW.plusSeconds(86400), NOW);
        long ended = popup(owner, "ENABLED", NOW.minusSeconds(3600), NOW, NOW);
        // When / Then
        var managed = data(owner, 0, 20);
        assertEquals(3, ids(managed).size());
        assertTrue(ids(managed).containsAll(List.of(Long.toString(active), Long.toString(hidden), Long.toString(ended))));
        var response = mvc.perform(get("/api/popups").param("size", "100")).andExpect(status().isOk()).andReturn();
        var publicData = JSON.readTree(response.getResponse().getContentAsString()).get("data");
        assertTrue(ids(publicData).contains(Long.toString(active)));
        assertFalse(ids(publicData).contains(Long.toString(hidden)));
        assertFalse(ids(publicData).contains(Long.toString(ended)));
        for (var item : publicData.get("items")) {
            assertEquals(7, item.size());
            assertTrue(List.of("UPCOMING", "OPEN", "SOLD_OUT").contains(item.get("status").asString()));
        }
        mvc.perform(get("/api/popups/{id}", hidden)).andExpect(status().isNotFound());
        mvc.perform(get("/api/popups/{id}", ended)).andExpect(status().isNotFound());
    }

    @Test
    void realApi15RegistrationAppearsImmediatelyAndReadsDoNotChangeStoredRows() throws Exception {
        // Given: a real registration, not a fake controller or direct creation-service stub.
        var created = create(owner, UUID.randomUUID().toString(), validBody()).andExpect(status().isCreated()).andReturn();
        var createdData = JSON.readTree(created.getResponse().getContentAsString()).path("data");
        assertTrue(createdData.path("popupId").isString());
        String id = createdData.path("popupId").asString();
        var before = snapshot();
        // When / Then
        var first = data(owner, 0, 20);
        assertEquals(List.of(id), ids(first));
        assertEquals("UPCOMING", first.get("items").get(0).get("status").asString());
        assertEquals(java.time.OffsetDateTime.parse(createdData.path("createdAt").asString()).toInstant(),
                java.time.OffsetDateTime.parse(first.path("items").get(0).path("createdAt").asString()).toInstant());
        assertEquals(ids(first), ids(data(owner, 0, 20)));
        assertEquals(before, snapshot());
    }

    @ParameterizedTest @ValueSource(strings = {"ENABLED", "DISABLED"})
    void endedTakesPrecedenceOverFutureOpeningAndAvailableCapacity(String visibility) throws Exception {
        // Given: a retained ended popup must not appear UPCOMING or OPEN, regardless of its other fields.
        long id = popup(owner, visibility, NOW.plusSeconds(60), NOW.minusSeconds(1), NOW);
        slot(id, NOW.plusSeconds(3600), NOW.plusSeconds(7200), 10, 0);
        // When: inspect status independently of the new createdAt field to expose its own Red condition.
        var response = list(owner, 0, 20).andExpect(status().isOk()).andReturn();
        var data = JSON.readTree(response.getResponse().getContentAsString()).path("data");
        // Then
        assertEquals(List.of(Long.toString(id)), ids(data));
        assertEquals("ENDED", data.path("items").get(0).path("status").asString());
        page(data, 0, 20, 1, 1, false);
    }

    @Test
    void creationMicrosecondsOrderBeforeDescendingIdentifierAcrossPages() throws Exception {
        // Given: the older creation deliberately receives the larger ID, within the same second.
        long newer = popup(owner, "ENABLED", NOW.plusSeconds(60), NOW.plusSeconds(86400), NOW.plusNanos(900000));
        long older = popup(owner, "ENABLED", NOW.plusSeconds(60), NOW.plusSeconds(86400), NOW.plusNanos(100000));
        // When / Then
        assertEquals(List.of(Long.toString(newer)), ids(data(owner, 0, 1)));
        assertEquals(List.of(Long.toString(older)), ids(data(owner, 1, 1)));
    }

    @Test
    void repeatReadsDoNotChangeEndedStatusCreationTimeOrStoredRows() throws Exception {
        // Given
        long ended = popup(owner, "DISABLED", NOW.minusSeconds(600), NOW.minusSeconds(1), NOW.minusSeconds(86400));
        var before = snapshot();
        // When
        var first = list(owner, 0, 20).andExpect(status().isOk()).andReturn();
        var second = list(owner, 0, 20).andExpect(status().isOk()).andReturn();
        // Then
        var firstJson = JSON.readTree(first.getResponse().getContentAsString());
        assertEquals(firstJson, JSON.readTree(second.getResponse().getContentAsString()));
        assertEquals(before, snapshot());
        var item = firstJson.path("data").path("items").get(0);
        assertEquals(Long.toString(ended), item.path("popupId").asString());
        assertEquals("ENDED", item.path("status").asString());
        assertEquals(NOW.minusSeconds(86400), java.time.OffsetDateTime.parse(item.path("createdAt").asString()).toInstant());
    }
}
