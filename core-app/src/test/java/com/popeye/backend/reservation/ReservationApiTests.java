package com.popeye.backend.reservation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.popeye.backend.reservation.EntryAccessVerifier.Granted;
import com.popeye.backend.reservation.EntryAccessVerifier.Rejection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReservationApiTests {

    private static final Instant NOW = Instant.parse("2030-06-01T11:00:00Z");
    private static final long POPUP = 44001;
    private static final long SLOT = 44002;
    private static final long OTHER_SLOT = 44003;
    private static final String TOKEN = "issued-entry-token";
    private static final JsonMapper JSON = new JsonMapper();

    @TestBean(name = "applicationClock", methodName = "fixedClock", enforceOverride = true)
    private Clock applicationClock;

    @MockitoBean
    private EntryAccessVerifier entryAccess;

    @MockitoSpyBean
    private ReservationRepository reservations;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private Member first;
    private Member second;

    static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @BeforeEach
    void setUp() throws Exception {
        first = register("reservation-first@example.test");
        second = register("reservation-second@example.test");
        jdbc.sql("""
                INSERT INTO popups (id, owner_id, name, location, description, operation_start_date,
                                    operation_ends_at, booking_opens_at, max_companions, visibility)
                VALUES (?, ?, '팝업', '서울', '팝업 소개', '2030-06-01', '2030-06-01 18:00:00',
                        FROM_UNIXTIME(?), 2, 'ENABLED')
                """).params(POPUP, first.id(), NOW.minusSeconds(3600).getEpochSecond()).update();
        insertSlot(SLOT, 1);
        insertSlot(OTHER_SLOT, 2);
        allow(first, UUID.randomUUID());
        allow(second, UUID.randomUUID());
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM reservations WHERE popup_id = ?").param(POPUP).update();
        jdbc.sql("DELETE FROM popup_slots WHERE popup_id = ?").param(POPUP).update();
        jdbc.sql("DELETE FROM popups WHERE id = ?").param(POPUP).update();
        jdbc.sql("DELETE FROM users WHERE email IN ('reservation-first@example.test', 'reservation-second@example.test')")
                .update();
    }

    @Test
    void returnsACommittedReservationAndIncrementsTheBookedCount() throws Exception {
        var isolation = new AtomicReference<String>();
        doAnswer(call -> {
            isolation.set(jdbc.sql("SELECT @@transaction_isolation").query(String.class).single());
            return call.callRealMethod();
        }).when(reservations).insert(any(), any(), anyString(), any());

        var response = mvc.perform(reserve(first, SLOT, UUID.randomUUID()))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("RESERVATION_CONFIRMED"))
                .andExpect(jsonPath("$.data.popupId").value(Long.toString(POPUP)))
                .andExpect(jsonPath("$.data.slotId").value(Long.toString(SLOT)))
                .andExpect(jsonPath("$.data.createdAt").value("2030-06-01T20:00:00+09:00"))
                .andReturn().getResponse();
        String id = JSON.readTree(response.getContentAsString()).path("data").path("reservationId").asString();
        assertThat(jdbc.sql("SELECT user_id FROM reservations WHERE id = ?").param(Long.parseLong(id))
                .query(Long.class).single()).isEqualTo(first.id());
        assertThat(bookedCount(SLOT)).isEqualTo(1);
        assertThat(isolation.get()).isEqualTo("READ-COMMITTED");
    }

    @ParameterizedTest
    @CsvSource({"false, 409", "true, 200"})
    void serializesConcurrentBookingsForTheLastSeatOrTheSameMember(boolean sameMember, int otherStatus)
            throws Exception {
        var barrier = new CyclicBarrier(2);
        Member otherMember = sameMember ? first : second;
        long otherSlot = sameMember ? OTHER_SLOT : SLOT;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var left = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return mvc.perform(reserve(first, SLOT, UUID.randomUUID())).andReturn().getResponse().getStatus();
            });
            var right = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return mvc.perform(reserve(otherMember, otherSlot, UUID.randomUUID()))
                        .andReturn().getResponse().getStatus();
            });
            assertThat(List.of(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, otherStatus);
        }
        assertThat(bookedCount(SLOT) + bookedCount(OTHER_SLOT)).isEqualTo(1);
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void differentMembersCanBookDifferentSlotsInTheSamePopupConcurrently() throws Exception {
        var beforeInsert = new CyclicBarrier(2);
        doAnswer(call -> {
            beforeInsert.await(5, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(reservations).insert(any(), any(), anyString(), any());

        try (var executor = Executors.newFixedThreadPool(2)) {
            var left = executor.submit(() -> mvc.perform(reserve(first, SLOT, UUID.randomUUID()))
                    .andReturn().getResponse().getStatus());
            var right = executor.submit(() -> mvc.perform(reserve(second, OTHER_SLOT, UUID.randomUUID()))
                    .andReturn().getResponse().getStatus());
            assertThat(List.of(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS)))
                    .containsExactly(201, 201);
        }
        assertThat(bookedCount(SLOT)).isEqualTo(1);
        assertThat(bookedCount(OTHER_SLOT)).isEqualTo(1);
        assertThat(reservationCount()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT slot_id FROM reservations WHERE popup_id = ? AND user_id = ?")
                .params(POPUP, first.id()).query(Long.class).single()).isEqualTo(SLOT);
        assertThat(jdbc.sql("SELECT slot_id FROM reservations WHERE popup_id = ? AND user_id = ?")
                .params(POPUP, second.id()).query(Long.class).single()).isEqualTo(OTHER_SLOT);
    }

    @Test
    void rollsBackTheSeatWhenTheReservationInsertViolatesTheTicketConstraint() throws Exception {
        UUID ticket = UUID.randomUUID();
        allow(first, ticket);
        allow(second, ticket);
        mvc.perform(reserve(first, OTHER_SLOT, UUID.randomUUID())).andExpect(status().isCreated());

        mvc.perform(reserve(second, SLOT, UUID.randomUUID()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_ENTERED"));

        assertThat(bookedCount(SLOT)).isZero();
        assertThat(bookedCount(OTHER_SLOT)).isEqualTo(1);
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void returnsExistingReservationDespiteExpiredEntryAndRejectsChangedSameKey() throws Exception {
        UUID key = UUID.randomUUID();
        UUID alias = UUID.randomUUID();
        mvc.perform(reserve(first, SLOT, key)).andExpect(status().isCreated());
        when(entryAccess.verify(first.id(), POPUP, TOKEN, NOW)).thenReturn(Rejection.ENTRY_EXPIRED);

        mvc.perform(reserve(first, SLOT, key)).andExpect(status().isOk());
        mvc.perform(reserve(first, OTHER_SLOT, key))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        mvc.perform(reserve(first, OTHER_SLOT, alias))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.slotId").value(Long.toString(SLOT)));
        mvc.perform(reserve(first, SLOT, alias))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        assertThat(reservationCount()).isEqualTo(1);
        assertThat(bookedCount(OTHER_SLOT)).isZero();
    }

    @Test
    void rejectsNewBookingAtTheExactExpiryBoundaryAndBeforeTimerStart() throws Exception {
        UUID ticket = UUID.randomUUID();
        when(entryAccess.verify(first.id(), POPUP, TOKEN, NOW))
                .thenReturn(new Granted(ticket, Optional.empty()), new Granted(ticket, Optional.of(NOW)));

        mvc.perform(reserve(first, SLOT, UUID.randomUUID()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ENTRY_NOT_STARTED"));
        mvc.perform(reserve(first, SLOT, UUID.randomUUID()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ENTRY_EXPIRED"));
        assertThat(bookedCount(SLOT)).isZero();
    }

    @Test
    void validatesTheSlotAndIdempotencyKeyAndKeepsOtherSlotsAvailable() throws Exception {
        mvc.perform(reserve(first, 99999, UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TIME_SLOT_NOT_FOUND"));
        mvc.perform(reserve(first, SLOT, UUID.randomUUID()).header("Idempotency-Key", "duplicate"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("Idempotency-Key"));

        mvc.perform(reserve(first, SLOT, UUID.randomUUID())).andExpect(status().isCreated());
        mvc.perform(reserve(second, SLOT, UUID.randomUUID()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SLOT_SOLD_OUT"));
    }

    @Test
    void documentsTheReservationRequestAndSuccessResponses() throws Exception {
        mvc.perform(get("/v3/api-docs/reservation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/reservations'].post.security[0].bearerAuth").exists())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/reservations'].post.responses['200']").exists())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/reservations'].post.responses['201']").exists());
    }

    private void allow(Member member, UUID ticket) {
        when(entryAccess.verify(member.id(), POPUP, TOKEN, NOW))
                .thenReturn(new Granted(ticket, Optional.of(NOW.plusSeconds(300))));
    }

    private MockHttpServletRequestBuilder reserve(Member member, long slot, UUID key) {
        return post("/api/popups/{popupId}/reservations", POPUP)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, member.authorization())
                .header("X-Entry-Token", TOKEN)
                .header("Idempotency-Key", key.toString())
                .content("""
                        {"slotId":"%s"}
                        """.formatted(slot));
    }

    private Member register(String email) throws Exception {
        var signup = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
                {"email":"%s","password":"Example!123","name":"예약 회원",
                 "birthDate":"2000-01-01","gender":"UNDISCLOSED","phone":"01012345678"}
                """.formatted(email))).andExpect(status().isCreated()).andReturn().getResponse();
        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
                {"email":"%s","password":"Example!123"}
                """.formatted(email))).andExpect(status().isOk()).andReturn().getResponse();
        return new Member(JSON.readTree(signup.getContentAsString()).path("data").path("memberId").asLong(),
                "Bearer " + JSON.readTree(login.getContentAsString()).path("data").path("accessToken").asString());
    }

    private void insertSlot(long slot, int capacity) {
        jdbc.sql("""
                INSERT INTO popup_slots (id, popup_id, starts_at, ends_at, capacity)
                VALUES (?, ?, FROM_UNIXTIME(?), FROM_UNIXTIME(?), ?)
                """).params(slot, POPUP, NOW.plusSeconds(3600).getEpochSecond(),
                NOW.plusSeconds(7200).getEpochSecond(), capacity).update();
    }

    private int bookedCount(long slot) {
        return jdbc.sql("SELECT booked_count FROM popup_slots WHERE id = ?").param(slot)
                .query(Integer.class).single();
    }

    private long reservationCount() {
        return jdbc.sql("SELECT COUNT(*) FROM reservations WHERE popup_id = ?").param(POPUP)
                .query(Long.class).single();
    }

    private record Member(long id, String authorization) {}
}
