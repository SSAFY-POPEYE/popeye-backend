package com.popeye.backend.popup;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.popeye.backend.reservation.EntryAccessVerifier;
import com.popeye.backend.reservation.EntryAccessVerifier.Granted;
import com.popeye.backend.reservation.EntryAccessVerifier.Rejection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PopupTimeSlotApiTests {

    private static final Instant NOW = Instant.parse("2030-06-01T11:00:00Z");
    private static final long POPUP_ID = 43002;
    private static final String PATH = "/api/popups/{popupId}/time-slots";
    private static final String ENTRY_HEADER = "X-Entry-Token";
    private static final String TOKEN = "issued-entry-token";
    private static final Granted ENTRY_BEFORE_TIMER = new Granted(
            UUID.fromString("ae1140c4-aebe-4201-b7d3-543adcab4b76"), Optional.empty());

    @TestBean(name = "applicationClock", methodName = "fixedClock", enforceOverride = true)
    private Clock applicationClock;

    @MockitoBean
    private EntryAccessVerifier entryAccess;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private long memberId;
    private String authorization;

    @BeforeEach
    void createMemberAndPopup() throws Exception {
        var json = new JsonMapper();
        var signup = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"popup-time-slots@example.test","password":"Example!123","name":"테스트 회원",
                                 "birthDate":"2000-01-01","gender":"UNDISCLOSED","phone":"01012345678"}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse();
        memberId = json.readTree(signup.getContentAsString()).path("data").path("memberId").asLong();

        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"popup-time-slots@example.test","password":"Example!123"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse();
        authorization = "Bearer " + json.readTree(login.getContentAsString()).path("data").path("accessToken").asString();

        jdbc.sql("""
                INSERT INTO popups (id, owner_id, name, location, description, operation_start_date,
                                    operation_ends_at, booking_opens_at, max_companions, visibility)
                VALUES (?, ?, '팝업', '서울', '팝업 소개', '2030-06-01', '2030-06-01 18:00:00',
                        FROM_UNIXTIME(?), 2, 'ENABLED')
                """).params(POPUP_ID, memberId, NOW.minusSeconds(3600).getEpochSecond()).update();
    }

    @Test
    void returnsPartialSelloutInStartTimeOrderWithoutChangingInventory() throws Exception {
        insertSlot(43004, 7200, 2, 2);
        insertSlot(43003, 3600, 10, 3);
        insertSlot(43005, 0, 10, 0);
        insertSlot(43006, 25200, 10, 0);
        when(entryAccess.verify(memberId, POPUP_ID, TOKEN, NOW)).thenReturn(ENTRY_BEFORE_TIMER);

        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {
                          "code": "TIME_SLOT_LIST",
                          "data": {
                            "popupId": "43002",
                            "maxCompanions": 2,
                            "timeSlots": [
                              {"slotId":"43003","startsAt":"2030-06-01T21:00:00+09:00",
                               "endsAt":"2030-06-01T22:00:00+09:00","remainingCapacity":7,"status":"AVAILABLE"},
                              {"slotId":"43004","startsAt":"2030-06-01T22:00:00+09:00",
                               "endsAt":"2030-06-01T23:00:00+09:00","remainingCapacity":0,"status":"SOLD_OUT"}
                            ],
                            "observedAt": "2030-06-01T20:00:00+09:00"
                          }
                        }
                        """, JsonCompareMode.STRICT));

        assertThat(jdbc.sql("SELECT booked_count FROM popup_slots WHERE id = 43003")
                .query(Integer.class).single()).isEqualTo(3);
    }

    @Test
    void returnsConflictWhenEveryEligibleSlotIsSoldOut() throws Exception {
        insertSlot(43003, 3600, 2, 2);
        insertSlot(43004, 7200, 3, 3);
        when(entryAccess.verify(memberId, POPUP_ID, TOKEN, NOW)).thenReturn(ENTRY_BEFORE_TIMER);

        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("POPUP_SOLD_OUT"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0, 25200})
    void allPopupApisReportSoldOutWithoutAnEligibleSlot(Long startOffset) throws Exception {
        if (startOffset != null) {
            insertSlot(43003, startOffset, 10, 0);
        }
        when(entryAccess.verify(memberId, POPUP_ID, TOKEN, NOW)).thenReturn(ENTRY_BEFORE_TIMER);

        expectPublicBookingStatus("SOLD_OUT");
        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POPUP_SOLD_OUT"));
    }

    @Test
    void allPopupApisAllowASlotEndingExactlyAtOperationEnd() throws Exception {
        insertSlot(43003, 21600, 10, 3);
        when(entryAccess.verify(memberId, POPUP_ID, TOKEN, NOW)).thenReturn(ENTRY_BEFORE_TIMER);

        expectPublicBookingStatus("OPEN");
        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeSlots[0].remainingCapacity").value(7));
    }

    private void expectPublicBookingStatus(String expected) throws Exception {
        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.popupId == '43002')].status").value(contains(expected)));
        mvc.perform(get("/api/popups/{popupId}", POPUP_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(expected));
    }

    @Test
    void returnsNotFoundForAMissingPopup() throws Exception {
        long missing = POPUP_ID + 100;
        when(entryAccess.verify(memberId, missing, TOKEN, NOW)).thenReturn(ENTRY_BEFORE_TIMER);

        mvc.perform(authenticatedGet(missing).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POPUP_NOT_FOUND"));
    }

    @Test
    void requiresAnAuthenticatedMemberAndExactlyOneEntryToken() throws Exception {
        mvc.perform(get(PATH, POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(authenticatedGet(POPUP_ID))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_ENTERED"));

        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN, "another-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_ENTERED"));

        verifyNoInteractions(entryAccess);
    }

    @Test
    void distinguishesExpiredEntryFromAnEntryForAnotherMemberOrPopup() throws Exception {
        when(entryAccess.verify(memberId, POPUP_ID, TOKEN, NOW)).thenReturn(Rejection.NOT_ENTERED, Rejection.ENTRY_EXPIRED);

        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_ENTERED"));

        mvc.perform(authenticatedGet(POPUP_ID).header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("ENTRY_EXPIRED"));
    }

    @Test
    void rejectsInvalidPopupIdsBeforeCheckingEntry() throws Exception {
        mvc.perform(authenticatedGet("9223372036854775808").header(ENTRY_HEADER, TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("popupId"));

        verifyNoInteractions(entryAccess);
    }

    @Test
    void documentsTheProtectedRouteAndResponses() throws Exception {
        mvc.perform(get("/v3/api-docs/popup"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/time-slots'].get.parameters[?(@.name == 'X-Entry-Token')].required")
                        .value(contains(true)))
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/time-slots'].get.security[0].bearerAuth").exists())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/time-slots'].get.responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}/time-slots'].get.responses['501']").exists());
    }

    private MockHttpServletRequestBuilder authenticatedGet(Object popupId) {
        return get(PATH, popupId).header(HttpHeaders.AUTHORIZATION, authorization);
    }

    private void insertSlot(long slotId, long startOffset, int capacity, int booked) {
        long startsAt = NOW.plusSeconds(startOffset).getEpochSecond();
        jdbc.sql("""
                INSERT INTO popup_slots (id, popup_id, starts_at, ends_at, capacity, booked_count)
                VALUES (?, ?, FROM_UNIXTIME(?), FROM_UNIXTIME(?), ?, ?)
                """).params(slotId, POPUP_ID, startsAt, startsAt + 3600, capacity, booked).update();
    }
}
