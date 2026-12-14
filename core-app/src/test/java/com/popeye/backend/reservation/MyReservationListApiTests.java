package com.popeye.backend.reservation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import com.popeye.backend.member.TestAccessTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static com.popeye.backend.reservation.ReservationFixtures.MEMBER_ID;
import static com.popeye.backend.reservation.ReservationFixtures.OTHER_MEMBER_ID;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MyReservationListApiTests {

    private static final Instant NOW = Instant.parse("2030-06-01T11:00:00Z");
    private static final Instant ENDS_AT = Instant.parse("2030-06-03T15:00:00Z");
    private static final Instant CREATED_AT = Instant.parse("2030-06-01T05:00:40Z");

    @TestBean(name = "applicationClock", methodName = "fixedClock", enforceOverride = true)
    private Clock applicationClock;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private ApplicationContext context;

    private ReservationFixtures fixtures;

    static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @BeforeEach
    void insertMembers() {
        fixtures = new ReservationFixtures(jdbc);
        fixtures.insertMembers();
    }

    @Test
    void returnsOnlyOwnReservationsWithTheDetailShapeAndPageMetadata() throws Exception {
        // Given
        reserve(42030, MEMBER_ID, CREATED_AT);
        reserve(42031, OTHER_MEMBER_ID, CREATED_AT.plusSeconds(60));

        // When / Then
        mvc.perform(get("/members/me/reservations").header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {
                          "code": "MY_RESERVATION_LIST",
                          "data": {
                            "items": [{
                              "reservationId": "42030",
                              "reservationNumber": "PE-TEST-42030",
                              "popup": {"popupId": "42130", "name": "팝업 42030", "location": "서울 성동구",
                                        "maxCompanions": 1},
                              "timeSlot": {"slotId": "42230", "startsAt": "2030-06-02T13:00:00+09:00",
                                           "endsAt": "2030-06-02T14:00:00+09:00"},
                              "createdAt": "2030-06-01T14:00:40+09:00"
                            }],
                            "page": 0, "size": 20, "totalElements": 1, "totalPages": 1, "hasNext": false
                          }
                        }
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void ordersByNewestCreationThenByHigherReservationId() throws Exception {
        // Given
        reserve(42030, MEMBER_ID, CREATED_AT);
        reserve(42031, MEMBER_ID, CREATED_AT.plusSeconds(60));
        reserve(42032, MEMBER_ID, CREATED_AT.plusSeconds(60));

        // When / Then
        mvc.perform(get("/members/me/reservations").header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].reservationId").value(contains("42032", "42031", "42030")));
    }

    @Test
    void pagesThroughReservationsWithHasNext() throws Exception {
        // Given
        reserve(42030, MEMBER_ID, CREATED_AT);
        reserve(42031, MEMBER_ID, CREATED_AT.plusSeconds(60));
        reserve(42032, MEMBER_ID, CREATED_AT.plusSeconds(120));

        // When / Then
        mvc.perform(get("/members/me/reservations").param("page", "1").param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].reservationId").value(contains("42030")))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(false));
        mvc.perform(get("/members/me/reservations").param("page", "0").param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(jsonPath("$.data.items[*].reservationId").value(contains("42032", "42031")))
                .andExpect(jsonPath("$.data.hasNext").value(true));
    }

    @Test
    void returnsAnEmptyListWhenTheMemberHasNoReservations() throws Exception {
        // Given
        reserve(42031, OTHER_MEMBER_ID, CREATED_AT);

        // When / Then
        mvc.perform(get("/members/me/reservations").header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":"MY_RESERVATION_LIST","data":{"items":[],"page":0,"size":20,
                         "totalElements":0,"totalPages":0,"hasNext":false}}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void returnsEmptyItemsWithTotalsBeyondTheLastPage() throws Exception {
        // Given
        reserve(42030, MEMBER_ID, CREATED_AT);

        // When / Then
        mvc.perform(get("/members/me/reservations").param("page", "5")
                        .header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.page").value(5))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.totalPages").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    void ignoresAnotherMemberIdSentInTheQuery() throws Exception {
        // Given
        reserve(42031, OTHER_MEMBER_ID, CREATED_AT);

        // When / Then
        mvc.perform(get("/members/me/reservations").param("memberId", Long.toString(OTHER_MEMBER_ID))
                        .param("userId", Long.toString(OTHER_MEMBER_ID))
                        .header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void acceptsTheLargestAllowedPageSize() throws Exception {
        // When / Then
        mvc.perform(get("/members/me/reservations").param("size", "100")
                        .header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(100));
    }

    @ParameterizedTest
    @CsvSource({"page,-1", "page,abc", "size,0", "size,101", "size,abc"})
    void rejectsInvalidPaginationWithTheCommonErrorContract(String field, String value) throws Exception {
        // When / Then
        mvc.perform(get("/members/me/reservations").param(field, value)
                        .header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("페이지 조회 조건을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field))
                .andExpect(jsonPath("$.fieldErrors[0].reason").isNotEmpty());
    }

    @Test
    void requiresAuthentication() throws Exception {
        // When / Then
        mvc.perform(get("/members/me/reservations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    /** Each reservation uses its own popup because one member may reserve a popup only once. */
    private void reserve(long reservationId, long memberId, Instant createdAt) {
        long popupId = reservationId + 100;
        long slotId = reservationId + 200;
        fixtures.insertPopup(popupId, "팝업 " + reservationId, "ENABLED", ENDS_AT);
        fixtures.insertSlot(slotId, popupId, Instant.parse("2030-06-02T04:00:00Z"),
                Instant.parse("2030-06-02T05:00:00Z"));
        fixtures.insertReservation(reservationId, popupId, slotId, memberId, createdAt);
    }

    private String bearer(long memberId) {
        return TestAccessTokens.bearer(context, memberId);
    }
}
