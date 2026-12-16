package com.popeye.backend.popup;

import java.time.Instant;
import java.time.OffsetDateTime;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** API-17 / FN-12, Refs #72. Real HTTP, JWT and disposable MySQL; no detail implementation in tests. */
@SpringBootTest(properties = "management.health.redis.enabled=false")
@AutoConfigureMockMvc
@Transactional
class HostPopupDetailDatabaseTests extends HostPopupListDatabaseSupport {
    private ResultActions request(long member, long popup) throws Exception {
        return mvc.perform(get("/api/host/popups/{popupId}", popup)
                .header("Authorization", "Bearer " + token(member)));
    }

    private JsonNode detail(long member, long popup) throws Exception {
        var result = request(member, popup).andExpect(status().isOk())
                .andDo(HostPopupListContractSupport::assertHostResponse).andReturn();
        var json = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals(2, json.size());
        assertEquals("HOST_POPUP_DETAIL", json.path("code").asString());
        var data = json.path("data");
        assertEquals(11, data.size());
        assertTrue(data.path("popupId").isString());
        assertEquals(Long.toString(popup), data.path("popupId").asString());
        assertTrue(data.path("createdAt").isString());
        assertDoesNotThrow(() -> OffsetDateTime.parse(data.path("createdAt").asString()));
        assertTrue(data.path("timeSlots").isArray());
        for (var slot : data.path("timeSlots")) {
            assertEquals(4, slot.size());
            assertTrue(slot.path("slotId").isString());
            assertTrue(slot.path("slotId").asString().matches("[1-9][0-9]*"));
            assertDoesNotThrow(() -> OffsetDateTime.parse(slot.path("startsAt").asString()));
            assertDoesNotThrow(() -> OffsetDateTime.parse(slot.path("endsAt").asString()));
            assertTrue(slot.path("capacity").isIntegralNumber());
            assertTrue(slot.path("capacity").asInt() >= 1);
        }
        return data;
    }

    @Test
    void returnsExactRegisteredInformationAndOriginalCapacityForEverySlot() throws Exception {
        // Given: insertion order differs from start-time order; full and past slots must remain visible.
        var createdAt = NOW.minusSeconds(86400).plusNanos(987654000);
        long id = popup(owner, "ENABLED", NOW.minusSeconds(60), NOW.plusSeconds(3 * 86400), createdAt);
        slot(id, NOW.plusSeconds(7200), NOW.plusSeconds(10800), 20, 19);
        slot(id, NOW.minusSeconds(7200), NOW.minusSeconds(3600), 7, 7);
        slot(id, NOW.plusSeconds(3600), NOW.plusSeconds(7200), 10, 10);
        // When
        var data = detail(owner, id);
        // Then
        assertEquals("API16 Popup", data.path("name").asString());
        assertEquals("Seoul", data.path("location").asString());
        assertEquals("Private description", data.path("description").asString());
        assertEquals("2030-05-30", data.path("operationStartDate").asString());
        assertEquals("2030-06-04", data.path("operationEndDate").asString());
        assertEquals(NOW.minusSeconds(60), OffsetDateTime.parse(data.path("bookingOpensAt").asString()).toInstant());
        assertEquals(2, data.path("maxCompanions").asInt());
        assertEquals("OPEN", data.path("status").asString());
        assertEquals(createdAt.truncatedTo(ChronoUnit.SECONDS), OffsetDateTime.parse(data.path("createdAt").asString()).toInstant());
        var slots = data.path("timeSlots");
        assertEquals(3, slots.size());
        assertEquals(List.of(7, 10, 20), java.util.stream.StreamSupport.stream(slots.spliterator(), false)
                .map(value -> value.path("capacity").asInt()).toList());
        var stored = jdbc.sql("SELECT id FROM popup_slots WHERE popup_id=? ORDER BY starts_at,id")
                .param(id).query(Long.class).list().stream().map(Object::toString).toList();
        assertEquals(stored, java.util.stream.StreamSupport.stream(slots.spliterator(), false)
                .map(value -> value.path("slotId").asString()).toList());
        for (String field : List.of("ownerId", "visibility", "bookedCount", "remainingCapacity", "reservations", "idempotencyKey"))
            assertFalse(data.has(field));
    }

    @ParameterizedTest @ValueSource(strings = {"ENABLED", "DISABLED"})
    void ownerCanReadEndedPopupWithAllSlotsEvenWhenPublicDetailHidesIt(String visibility) throws Exception {
        // Given
        long id = popup(owner, visibility, NOW.minusSeconds(86400), NOW, NOW.minusSeconds(172800));
        slot(id, NOW.minusSeconds(7200), NOW.minusSeconds(3600), 20, 20);
        // When / Then
        var data = detail(owner, id);
        assertEquals("ENDED", data.path("status").asString());
        assertEquals(1, data.path("timeSlots").size());
        assertEquals(20, data.path("timeSlots").get(0).path("capacity").asInt());
        mvc.perform(get("/api/popups/{popupId}", id)).andExpect(status().isNotFound());
    }

    static Stream<Arguments> states() {
        return Stream.of("ENABLED", "DISABLED").flatMap(visibility -> Stream.of(
                Arguments.of(visibility, 1L, 86400L, 3600L, 7200L, 0, "UPCOMING"),
                Arguments.of(visibility, 0L, 86400L, 3600L, 7200L, 0, "OPEN"),
                Arguments.of(visibility, -1L, 86400L, 3600L, 7200L, 2, "SOLD_OUT"),
                Arguments.of(visibility, -1L, 86400L, -3600L, 3600L, 0, "SOLD_OUT"),
                Arguments.of(visibility, -1L, 3600L, 1800L, 7200L, 0, "SOLD_OUT"),
                Arguments.of(visibility, 1L, 0L, 3600L, 7200L, 0, "ENDED")));
    }

    @ParameterizedTest(name = "{0} expects {6}, case {index}") @MethodSource("states")
    void statusMatchesManagementListAndIncludesHiddenPopups(String visibility, long opens, long ends,
            long starts, long slotEnds, int booked, String expected) throws Exception {
        // Given
        long id = popup(owner, visibility, NOW.plusSeconds(opens), NOW.plusSeconds(ends), NOW);
        slot(id, NOW.plusSeconds(starts), NOW.plusSeconds(slotEnds), 2, booked);
        // When / Then
        assertEquals(expected, detail(owner, id).path("status").asString());
        assertEquals(expected, data(owner, 0, 20).path("items").get(0).path("status").asString());
    }

    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void endingAtCurrentInstantIsEndedAndBeforeEndingStillUsesBookingState(long microseconds) throws Exception {
        // Given
        long id = popup(owner, "ENABLED", NOW.minusSeconds(60), NOW.plus(microseconds, ChronoUnit.MICROS), NOW);
        // When / Then
        assertEquals(microseconds <= 0 ? "ENDED" : "SOLD_OUT", detail(owner, id).path("status").asString());
    }

    @Test
    void emptyTimeSlotsRemainAnEmptyArrayAndDoNotBorrowAnotherPopupsCapacity() throws Exception {
        // Given
        long mine = popup(owner, "ENABLED", NOW.minusSeconds(60), NOW.plusSeconds(86400), NOW);
        long foreign = popup(other);
        slot(foreign, NOW.plusSeconds(3600), NOW.plusSeconds(7200), 10, 0);
        // When / Then
        var data = detail(owner, mine);
        assertTrue(data.path("timeSlots").isEmpty());
        assertEquals("SOLD_OUT", data.path("status").asString());
    }

    @ParameterizedTest @ValueSource(strings = {"USER", "ADMIN"})
    void foreignPopupAndMissingPopupReturnIdentical404WithoutLeakingExistence(String role) throws Exception {
        // Given: ADMIN does not bypass the API-17 ownership contract.
        jdbc.sql("UPDATE users SET role=? WHERE id=?").param(role).param(owner).update();
        long foreign = popup(other);
        // When
        MvcResult denied = notFound(owner, foreign);
        MvcResult absent = notFound(owner, Long.MAX_VALUE);
        // Then
        assertEquals(JSON.readTree(denied.getResponse().getContentAsString()), JSON.readTree(absent.getResponse().getContentAsString()));
    }

    private MvcResult notFound(long member, long popup) throws Exception {
        return request(member, popup).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POPUP_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("찾을 수 없는 팝업이에요"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andDo(HostPopupListContractSupport::assertHostResponse).andReturn();
    }

    @Test
    void successiveOwnersAndSpoofedQueryCannotExpandOwnershipScope() throws Exception {
        // Given
        long mine = popup(owner);
        long theirs = popup(other);
        // When / Then
        detail(owner, mine);
        notFound(other, mine);
        detail(other, theirs);
        mvc.perform(get("/api/host/popups/{popupId}", theirs).header("Authorization", "Bearer " + token(owner))
                        .param("ownerId", Long.toString(other)).param("memberId", Long.toString(other)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("POPUP_NOT_FOUND"));
        detail(owner, mine);
    }

    @Test
    void repeatedDetailReadsPreserveTheWholeStoredAggregate() throws Exception {
        // Given
        long id = popup(owner, "DISABLED", NOW.minusSeconds(60), NOW, NOW.minusSeconds(86400));
        slot(id, NOW.minusSeconds(7200), NOW.minusSeconds(3600), 10, 9);
        var before = snapshot();
        // When
        var first = detail(owner, id);
        var second = detail(owner, id);
        // Then
        assertEquals(first, second);
        assertEquals(before, snapshot());
    }

    @Test
    void registeredPopupLinksCreationListAndDetailWithoutExposingCapacityPublicly() throws Exception {
        // Given
        var body = validBody();
        var created = create(owner, UUID.randomUUID().toString(), body).andExpect(status().isCreated()).andReturn();
        var creation = JSON.readTree(created.getResponse().getContentAsString()).path("data");
        long id = Long.parseLong(creation.path("popupId").asString());
        // When
        var detail = detail(owner, id);
        var item = data(owner, 0, 20).path("items").get(0);
        // Then
        assertEquals(creation.path("popupId"), detail.path("popupId"));
        assertEquals(item.path("popupId"), detail.path("popupId"));
        assertEquals(item.path("status"), detail.path("status"));
        assertEquals(OffsetDateTime.parse(creation.path("createdAt").asString()).toInstant(),
                OffsetDateTime.parse(detail.path("createdAt").asString()).toInstant());
        assertEquals(item.path("createdAt"), detail.path("createdAt"));
        var publicResult = mvc.perform(get("/api/popups/{popupId}", id)).andExpect(status().isOk()).andReturn();
        var publicData = JSON.readTree(publicResult.getResponse().getContentAsString()).path("data");
        assertFalse(publicData.has("createdAt"));
        for (var slot : publicData.path("timeSlots")) assertFalse(slot.has("capacity"));
    }
}
