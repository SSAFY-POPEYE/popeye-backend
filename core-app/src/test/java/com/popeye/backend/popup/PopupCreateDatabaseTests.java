package com.popeye.backend.popup;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import com.popeye.backend.popup.repository.PopupCreateRepository;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Disposable MySQL schema only. No test transaction: requests really commit on independent connections.
 * The runner disposes the whole schema after the suite, including future idempotency records.
 * Unique members isolate every test; no implementation-specific idempotency table is assumed. */
@SpringBootTest(properties = "management.health.redis.enabled=false")
@AutoConfigureMockMvc
class PopupCreateDatabaseTests extends PopupCreateContractSupport {
    @Autowired JdbcClient jdbc;
    @MockitoSpyBean PopupCreateRepository repository;
    long owner;
    final List<Long> members = new ArrayList<>();

    @BeforeEach void insertOwner() { owner = member(); }

    long member() {
        String email = "api15-" + UUID.randomUUID() + "@example.test";
        jdbc.sql("INSERT INTO users (email,password_hash,name,birth_date,gender,phone) "
                + "VALUES (?,'test-fixture','API15 Member','2000-01-01','UNDISCLOSED','01000000000')").param(email).update();
        long id = jdbc.sql("SELECT id FROM users WHERE email=?").param(email).query(Long.class).single();
        members.add(id);
        return id;
    }

    @AfterEach void cleanCommittedFixtures() {
        // Requests commit on independent connections. Remove only this test's members and popups
        // so public-list regression tests do not inherit these future operating dates.
        for (long id : members) {
            jdbc.sql("DELETE s FROM popup_slots s JOIN popups p ON p.id=s.popup_id WHERE p.owner_id=?").param(id).update();
            jdbc.sql("DELETE FROM popups WHERE owner_id=?").param(id).update();
            jdbc.sql("DELETE FROM users WHERE id=?").param(id).update();
        }
        members.clear();
    }

    long count(long user) {
        return jdbc.sql("SELECT COUNT(*) FROM popups WHERE owner_id=?").param(user).query(Long.class).single();
    }

    long slotCount(long user) {
        return jdbc.sql("SELECT COUNT(*) FROM popup_slots s JOIN popups p ON p.id=s.popup_id WHERE p.owner_id=?")
                .param(user).query(Long.class).single();
    }

    String id(MvcResult result) throws Exception {
        var json = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals("POPUP_CREATED", json.path("code").asString());
        assertEquals(2, json.size(), "Creation response contains code and data only");
        var data = json.path("data");
        assertEquals(2, data.size(), "Creation data contains popupId and createdAt only");
        assertTrue(data.path("popupId").isString());
        assertTrue(data.path("createdAt").isString());
        assertDoesNotThrow(() -> java.time.OffsetDateTime.parse(data.path("createdAt").asString()));
        String value = data.path("popupId").asString();
        assertTrue(value.matches("[1-9][0-9]*"));
        return value;
    }

    String first(String key, Map<String, Object> body) throws Exception {
        return id(create(owner, key, body).andExpect(status().isCreated()).andReturn());
    }

    @Test void storesOwnerDefaultsUtcTimesAndAppearsInPublicQueries() throws Exception {
        // Given
        var body = validBody();
        body.put("name", "  Summer Popup  "); body.put("location", "  Seoul  ");
        Collections.reverse(slots(body));
        // When
        String popupId = first(UUID.randomUUID().toString(), body);
        long key = Long.parseLong(popupId);
        // Then
        var popup = jdbc.sql("SELECT owner_id,name,location,description,visibility FROM popups WHERE id=?")
                .param(key).query().singleRow();
        assertEquals(owner, ((Number) popup.get("owner_id")).longValue());
        assertEquals("Summer Popup", popup.get("name")); assertEquals("Seoul", popup.get("location"));
        assertEquals(body.get("description"), popup.get("description")); assertEquals("ENABLED", popup.get("visibility"));
        assertEquals(LocalDateTime.parse("2030-06-04T15:00:00"),
                jdbc.sql("SELECT operation_ends_at FROM popups WHERE id=?").param(key).query(LocalDateTime.class).single());
        assertEquals(java.time.Instant.parse("2030-06-02T00:00:00Z").getEpochSecond(),
                jdbc.sql("SELECT UNIX_TIMESTAMP(booking_opens_at) FROM popups WHERE id=?")
                .param(key).query(Long.class).single());
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
        assertEquals(0L, jdbc.sql("SELECT SUM(booked_count) FROM popup_slots WHERE popup_id=?")
                .param(key).query(Long.class).single());
        assertEquals(List.of(50, 10), jdbc.sql("SELECT capacity FROM popup_slots WHERE popup_id=? ORDER BY starts_at")
                .param(key).query(Integer.class).list());
        mvc.perform(get("/api/popups/{id}", popupId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.popupId").value(popupId)).andExpect(jsonPath("$.data.location").value("Seoul"))
                .andExpect(jsonPath("$.data.operationStartDate").value("2030-06-03"))
                .andExpect(jsonPath("$.data.operationEndDate").value("2030-06-04"))
                .andExpect(jsonPath("$.data.bookingOpensAt").value("2030-06-02T09:00:00+09:00"))
                .andExpect(jsonPath("$.data.description").value(body.get("description")))
                .andExpect(jsonPath("$.data.maxCompanions").value(2))
                .andExpect(jsonPath("$.data.status").value("UPCOMING"))
                .andExpect(jsonPath("$.data.timeSlots[0].startsAt").value("2030-06-03T10:00:00+09:00"))
                .andExpect(jsonPath("$.data.timeSlots[1].endsAt").value("2030-06-04T11:00:00+09:00"));
        // Do not assume a particular global page position: other tests may have committed fixtures.
        boolean found = false;
        long maxPages = Math.ceilDiv(jdbc.sql("SELECT COUNT(*) FROM popups").query(Long.class).single(), 100);
        for (int page = 0; page < maxPages; page++) {
            var response = mvc.perform(get("/api/popups").param("page", Integer.toString(page)).param("size", "100"))
                    .andExpect(status().isOk()).andReturn();
            var data = JSON.readTree(response.getResponse().getContentAsString()).get("data");
            for (var item : data.get("items")) if (popupId.equals(item.get("popupId").asString())) found = true;
            if (found || !data.get("hasNext").asBoolean()) break;
        }
        assertTrue(found);
    }

    @Test void acceptsUpperBoundsSingleDayAndUnsortedAdjacentSlots() throws Exception {
        // Given
        var body = validBody(); body.put("name", "x".repeat(200)); body.put("location", "x".repeat(255));
        body.put("description", "x".repeat(10000)); body.put("maxCompanions", 10);
        body.put("operationEndDate", "2030-06-03");
        body.put("timeSlots", List.of(slot("2030-06-03T11:00:00+09:00", "2030-06-03T12:00:00+09:00", 10000),
                slot("2030-06-03T10:00:00+09:00", "2030-06-03T11:00:00+09:00", 1)));
        // When / Then
        first(UUID.randomUUID().toString(), body);
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
    }

    @Test void acceptsExactly500NonoverlappingSlotsAndZeroCompanions() throws Exception {
        // Given
        var body = validBody(); body.put("maxCompanions", 0);
        var start = java.time.OffsetDateTime.parse("2030-06-03T00:00:00+09:00");
        var times = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 500; i++) times.add(slot(start.plusMinutes(i).toString(), start.plusMinutes(i+1).toString(), 1));
        body.put("timeSlots", times);
        // When / Then
        first(UUID.randomUUID().toString(), body); assertEquals(500, slotCount(owner));
    }

    @Test void acceptsOneSlotAndEquivalentUtcOffsets() throws Exception {
        // Given
        var body = validBody(); body.put("operationEndDate", "2030-06-03");
        body.put("bookingOpensAt", "2030-06-02T00:00:00Z");
        body.put("timeSlots", List.of(slot("2030-06-03T01:00:00Z", "2030-06-03T02:00:00Z", 1)));
        // When / Then
        String popupId = first(UUID.randomUUID().toString(), body);
        mvc.perform(get("/api/popups/{id}", popupId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeSlots[0].startsAt").value("2030-06-03T10:00:00+09:00"));
        assertEquals(1, slotCount(owner));
    }

    @Test void sameKeyReplays200WithoutDuplicatePopupOrSlots() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); var body = validBody(); String popupId = first(key, body);
        // When / Then
        assertEquals(popupId, id(create(owner, key, body).andExpect(status().isOk()).andReturn()));
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
    }

    @Test void successfulReplaySurvivesBookingAndOperatingEndTimes() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); var body = validBody(); String popupId = first(key, body);
        // When: fresh valid JWT, same body, five days later (no sleep).
        TEST_CLOCK.set(NOW.plusSeconds(5 * 86400));
        // Then
        assertEquals(popupId, id(create(owner, key, body).andExpect(status().isOk()).andReturn()));
        assertEquals(1, count(owner));
    }

    @Test void changedBodyForSameKeyConflictsWithoutChangingOriginal() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); var body = validBody(); String popupId = first(key, body);
        body.put("name", "Different Popup");
        // When / Then
        create(owner, key, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
        assertEquals("Summer Popup", jdbc.sql("SELECT name FROM popups WHERE id=?")
                .param(Long.parseLong(popupId)).query(String.class).single());
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
    }

    @Test void differentMembersMayUseSameKeyIndependently() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); long other = member();
        // When
        String one = first(key, validBody());
        String two = id(create(other, key, validBody()).andExpect(status().isCreated()).andReturn());
        // Then
        assertNotEquals(one, two); assertEquals(1, count(owner)); assertEquals(1, count(other));
    }

    @Test void differentKeysAllowSeparateIdenticalPopups() throws Exception {
        // Given / When
        String one = first(UUID.randomUUID().toString(), validBody());
        String two = first(UUID.randomUUID().toString(), validBody());
        // Then
        assertNotEquals(one, two); assertEquals(2, count(owner)); assertEquals(4, slotCount(owner));
    }

    @Test void simultaneousSameKeyRequestsCommitExactlyOneSet() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); var body = validBody();
        // When
        var results = simultaneous(Collections.nCopies(6, () -> create(owner, key, body).andReturn()));
        // Then
        var ids = new HashSet<String>(); int created = 0;
        for (var result : results) {
            int actual = result.getResponse().getStatus();
            assertTrue(actual == 201 || actual == 200 || actual == 409, "Concurrent request actual status=" + actual);
            if (actual == 201) created++;
            if (actual == 409) {
                assertEquals("REQUEST_IN_PROGRESS", JSON.readTree(result.getResponse().getContentAsString()).path("code").asString());
            } else ids.add(id(result));
        }
        assertEquals(1, created); assertEquals(1, ids.size()); assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
        assertTrue(ids.contains(id(create(owner, key, body).andExpect(status().isOk()).andReturn())));
    }

    @Test void simultaneousDifferentBodiesHaveOneWinnerAndOneConflict() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); var one = validBody(); var two = validBody(); two.put("name", "Other");
        // When
        var results = simultaneous(List.of(() -> create(owner, key, one).andReturn(), () -> create(owner, key, two).andReturn()));
        // Then
        assertEquals(List.of(201,409), results.stream().map(r -> r.getResponse().getStatus()).sorted().toList());
        var conflict = results.stream().filter(r -> r.getResponse().getStatus() == 409).findFirst().orElseThrow();
        String conflictCode = JSON.readTree(conflict.getResponse().getContentAsString()).path("code").asString();
        assertTrue(java.util.Set.of("IDEMPOTENCY_KEY_REUSED", "REQUEST_IN_PROGRESS").contains(conflictCode));
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
    }

    @Test void invalidRequestPersistsNothingAndDoesNotConsumeKey() throws Exception {
        // Given
        String key = UUID.randomUUID().toString(); var body = validBody(); slots(body).get(1).put("capacity", 0);
        // When / Then
        create(owner, key, body).andExpect(status().isBadRequest());
        assertEquals(0, count(owner)); assertEquals(0, slotCount(owner));
        first(key, validBody()); assertEquals(1, count(owner));
    }

    @ParameterizedTest @ValueSource(strings = {"popupAndSlots", "idempotency"})
    void writeFailureRollsBackEntireAggregateAndAllowsSameKeyRetry(String boundary) throws Exception {
        // Given: real SQL writes execute before the injected exception in the request transaction.
        String key = UUID.randomUUID().toString(); var body = validBody();
        org.mockito.stubbing.Answer<Object> failAfterWrite = invocation -> {
            invocation.callRealMethod();
            assertEquals(1, count(owner));
            assertEquals(2, slotCount(owner));
            if (boundary.equals("idempotency")) assertEquals(1, requestCount(owner));
            throw new DataIntegrityViolationException("API15 injected failure");
        };
        if (boundary.equals("popupAndSlots"))
            doAnswer(failAfterWrite).when(repository).insert(eq(owner), any());
        else
            doAnswer(failAfterWrite).when(repository).record(eq(owner), any(), anyString(), anyLong());
        try {
            // When / Then
            create(owner, key, body).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(content().string(""));
            if (boundary.equals("popupAndSlots")) verify(repository).insert(eq(owner), any());
            else verify(repository).record(eq(owner), any(), anyString(), anyLong());
            assertEquals(0, count(owner)); assertEquals(0, slotCount(owner));
            assertEquals(0, requestCount(owner));
        } finally { reset(repository); }
        first(key, body); assertEquals(1, count(owner)); assertEquals(2, slotCount(owner));
        assertEquals(1, requestCount(owner));
    }

    long requestCount(long user) {
        return jdbc.sql("SELECT COUNT(*) FROM popup_create_requests WHERE owner_id=?")
                .param(user).query(Long.class).single();
    }

    @Test void acceptsLastOperatingDaySlotEndingAtFollowingMidnight() throws Exception {
        // Given
        var body = validBody(); body.put("operationEndDate", "2030-06-03");
        body.put("timeSlots", List.of(slot("2030-06-03T23:00:00+09:00", "2030-06-04T00:00:00+09:00", 1)));
        // When
        String popupId = first(UUID.randomUUID().toString(), body);
        // Then
        mvc.perform(get("/api/popups/{id}", popupId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operationEndDate").value("2030-06-03"))
                .andExpect(jsonPath("$.data.timeSlots[0].endsAt").value("2030-06-04T00:00:00+09:00"));
    }

    @Test void replayPreservesOriginalCreatedAtAndMatchesPersistedCreationTimeTruncatedToSeconds() throws Exception {
        // Given: the response drops fractional seconds from the persisted database creation time.
        String key = UUID.randomUUID().toString();
        var body = validBody();
        var first = create(owner, key, body).andExpect(status().isCreated()).andReturn();
        var saved = jdbc.sql("SELECT id, UNIX_TIMESTAMP(created_at) AS created_epoch FROM popups WHERE owner_id=?")
                .param(owner).query().singleRow();
        String savedId = saved.get("id").toString();
        var savedEpoch = new java.math.BigDecimal(saved.get("created_epoch").toString());
        TEST_CLOCK.set(NOW.plusSeconds(60));
        // When
        var replay = create(owner, key, body).andExpect(status().isOk()).andReturn();
        // Then
        var firstJson = JSON.readTree(first.getResponse().getContentAsString());
        var replayJson = JSON.readTree(replay.getResponse().getContentAsString());
        assertEquals(firstJson, replayJson, "Replay must return the original creation timestamp and identifier");
        assertEquals(savedId, id(replay));
        var createdAt = java.time.OffsetDateTime.parse(replayJson.path("data").path("createdAt").asString()).toInstant();
        var expectedCreatedAt = java.time.Instant.ofEpochSecond(
                savedEpoch.setScale(0, java.math.RoundingMode.FLOOR).longValueExact());
        assertEquals(expectedCreatedAt, createdAt, "Response must truncate DB fractional seconds without rounding");
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner)); assertEquals(1, requestCount(owner));
    }

    @ParameterizedTest @ValueSource(strings = {"name", "description", "capacity"})
    void changedContentUsesNotionKeyReuseCodeAndKeepsOriginalAggregate(String field) throws Exception {
        // Given: do not parse success first, so the conflict code can be checked independently of its wrapper.
        String key = UUID.randomUUID().toString();
        var body = validBody();
        create(owner, key, body).andExpect(status().isCreated());
        if (field.equals("capacity")) slots(body).getFirst().put("capacity", 51);
        else body.put(field, "Changed value");
        // When / Then
        create(owner, key, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
        assertEquals("Summer Popup", jdbc.sql("SELECT name FROM popups WHERE owner_id=?")
                .param(owner).query(String.class).single());
        assertEquals("First line\nSecond line", jdbc.sql("SELECT description FROM popups WHERE owner_id=?")
                .param(owner).query(String.class).single());
        assertEquals(List.of(50, 10), jdbc.sql("SELECT capacity FROM popup_slots s JOIN popups p ON p.id=s.popup_id "
                + "WHERE p.owner_id=? ORDER BY s.starts_at").param(owner).query(Integer.class).list());
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner)); assertEquals(1, requestCount(owner));
    }

    @Test void duplicateWhileFirstRequestIsHeldReturnsRequestInProgressBeforeCommit() throws Exception {
        // Given: hold the real first transaction after aggregate writes and before success-result storage.
        String key = UUID.randomUUID().toString();
        var body = validBody();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS), "Test must release the first transaction");
            return invocation.callRealMethod();
        }).when(repository).record(eq(owner), any(), anyString(), anyLong());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var firstRequest = pool.submit(() -> create(owner, key, body).andExpect(status().isCreated()).andReturn());
            java.util.concurrent.Future<MvcResult> duplicate = null;
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS), "First request must reach result storage");
                assertEquals(0, count(owner), "Uncommitted aggregate must not be visible from another connection");
                // When
                duplicate = pool.submit(() -> create(owner, key, body).andReturn());
                MvcResult response;
                try { response = duplicate.get(2, TimeUnit.SECONDS); }
                catch (java.util.concurrent.TimeoutException exception) {
                    throw new AssertionError("An in-progress duplicate must return 409 REQUEST_IN_PROGRESS while the first request is held", exception);
                }
                // Then
                assertEquals(409, response.getResponse().getStatus());
                assertEquals("REQUEST_IN_PROGRESS", JSON.readTree(response.getResponse().getContentAsString()).path("code").asString());
                assertEquals(0, count(owner));
            } finally {
                release.countDown();
                firstRequest.get(10, TimeUnit.SECONDS);
                if (duplicate != null) duplicate.get(10, TimeUnit.SECONDS);
            }
        } finally { release.countDown(); reset(repository); }
        assertEquals(1, count(owner)); assertEquals(2, slotCount(owner)); assertEquals(1, requestCount(owner));
        create(owner, key, body).andExpect(status().isOk());
    }

    @Test void userRoleCanCreateAndInvalidOwnerOverrideCannotChangeOwnership() throws Exception {
        // Given
        assertEquals("USER", jdbc.sql("SELECT role FROM users WHERE id=?").param(owner).query(String.class).single());
        String key = UUID.randomUUID().toString();
        var body = validBody();
        body.put("ownerId", member());
        // When / Then: preserve existing strict unknown-field policy; rejected input must not consume the key.
        create(owner, key, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[*].field").value(org.hamcrest.Matchers.hasItem("ownerId")));
        assertEquals(0, count(owner)); assertEquals(0, requestCount(owner));
        create(owner, key, validBody()).andExpect(status().isCreated());
        assertEquals(owner, jdbc.sql("SELECT owner_id FROM popups WHERE owner_id=?").param(owner).query(Long.class).single());
    }

    static List<MvcResult> simultaneous(List<Callable<MvcResult>> tasks) throws Exception {
        var ready = new CountDownLatch(tasks.size()); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(tasks.size())) {
            var futures = tasks.stream().map(task -> pool.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new AssertionError("Concurrent start timed out");
                return task.call();
            })).toList();
            try { assertTrue(ready.await(10, TimeUnit.SECONDS)); } finally { start.countDown(); }
            var results = new ArrayList<MvcResult>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        }
    }
}
