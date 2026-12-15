package com.popeye.backend.reservation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import com.popeye.backend.member.TestAccessTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ReservationDetailApiTests {

    private static final Instant NOW = Instant.parse("2030-06-01T11:00:00Z");
    private static final Instant ENDS_AT = Instant.parse("2030-06-03T15:00:00Z");
    private static final long POPUP_ID = 42010;
    private static final long SLOT_ID = 42020;
    private static final long RESERVATION_ID = 42030;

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
    void returnsOwnReservationWithStringIdsAndSeoulOffsets() throws Exception {
        // Given
        fixtures.insertPopup(POPUP_ID, "POP-EYE 체험 팝업", "ENABLED", ENDS_AT);
        fixtures.insertSlot(SLOT_ID, POPUP_ID, Instant.parse("2030-06-02T04:00:00Z"),
                Instant.parse("2030-06-02T05:00:00Z"));
        fixtures.insertReservation(RESERVATION_ID, POPUP_ID, SLOT_ID, MEMBER_ID,
                Instant.parse("2030-06-01T05:00:40Z"));

        // When / Then
        mvc.perform(get("/api/reservations/{reservationId}", RESERVATION_ID).header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {
                          "code": "RESERVATION_DETAIL",
                          "data": {
                            "reservationId": "42030",
                            "reservationNumber": "PE-TEST-42030",
                            "popup": {
                              "popupId": "42010",
                              "name": "POP-EYE 체험 팝업",
                              "location": "서울 성동구",
                              "maxCompanions": 1
                            },
                            "timeSlot": {
                              "slotId": "42020",
                              "startsAt": "2030-06-02T13:00:00+09:00",
                              "endsAt": "2030-06-02T14:00:00+09:00"
                            },
                            "createdAt": "2030-06-01T14:00:40+09:00"
                          }
                        }
                        """, JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @CsvSource({"DISABLED,false", "ENABLED,true"})
    void ownReservationStaysVisibleAfterPopupIsHiddenOrEnded(String visibility, boolean ended) throws Exception {
        // Given
        fixtures.insertPopup(POPUP_ID, "팝업", visibility, ended ? NOW : ENDS_AT);
        fixtures.insertSlot(SLOT_ID, POPUP_ID, NOW.minusSeconds(7200), NOW.minusSeconds(3600));
        fixtures.insertReservation(RESERVATION_ID, POPUP_ID, SLOT_ID, MEMBER_ID, NOW.minusSeconds(86400));

        // When / Then
        mvc.perform(get("/api/reservations/{reservationId}", RESERVATION_ID).header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reservationId").value("42030"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void otherMembersAndMissingReservationsShareTheSameNotFoundContract(boolean exists) throws Exception {
        // Given
        if (exists) {
            fixtures.insertPopup(POPUP_ID, "팝업", "ENABLED", ENDS_AT);
            fixtures.insertSlot(SLOT_ID, POPUP_ID, NOW.plusSeconds(3600), NOW.plusSeconds(7200));
            fixtures.insertReservation(RESERVATION_ID, POPUP_ID, SLOT_ID, OTHER_MEMBER_ID, NOW);
        }

        // When / Then
        mvc.perform(get("/api/reservations/{reservationId}", RESERVATION_ID).header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {"code":"RESERVATION_NOT_FOUND","message":"찾을 수 없는 예약이에요.","fieldErrors":[]}
                        """, JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "-1", "0", "+1", "9223372036854775808"})
    void rejectsInvalidIdsWithTheCommonErrorContract(String invalidId) throws Exception {
        // When / Then
        mvc.perform(get("/api/reservations/{reservationId}", invalidId).header(HttpHeaders.AUTHORIZATION, bearer(MEMBER_ID)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("예약 ID를 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("reservationId"))
                .andExpect(jsonPath("$.fieldErrors[0].reason").isNotEmpty());
    }

    @Test
    void requiresAuthenticationBeforeLookingUpTheReservation() throws Exception {
        // When / Then
        mvc.perform(get("/api/reservations/{reservationId}", RESERVATION_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private String bearer(long memberId) {
        return TestAccessTokens.bearer(context, memberId);
    }
}
