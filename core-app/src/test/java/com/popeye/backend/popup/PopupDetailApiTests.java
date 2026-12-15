package com.popeye.backend.popup;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PopupDetailApiTests {

    private static final Instant NOW = Instant.parse("2030-06-01T11:00:00Z");
    private static final Instant ENDS_AT = Instant.parse("2030-06-02T15:00:00Z");
    private static final long OWNER_ID = 41001;
    private static final long POPUP_ID = 41002;

    @TestBean(name = "applicationClock", methodName = "fixedClock", enforceOverride = true)
    private Clock applicationClock;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @BeforeEach
    void insertOwner() {
        jdbc.sql("""
                INSERT INTO users (id, email, password_hash, name, birth_date, gender, phone)
                VALUES (?, 'popup-detail@example.test', 'fixture', '등록자', '2000-01-01', 'UNDISCLOSED', '01000000000')
                """).param(OWNER_ID).update();
    }

    @Test
    void returnsPublicDetailAndOrdersSlotsWithSeoulOffsets() throws Exception {
        insertPopup("ENABLED", NOW.plusSeconds(3600), ENDS_AT);
        insertSlot(41004, NOW.plusSeconds(16200), NOW.plusSeconds(19800), 0);
        insertSlot(41003, NOW.plusSeconds(12600), NOW.plusSeconds(16200), 0);

        mvc.perform(get("/api/popups/{popupId}", POPUP_ID))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {
                          "code": "POPUP_DETAIL",
                          "data": {
                            "popupId": "41002",
                            "name": "팝업 이름",
                            "location": "서울",
                            "description": "팝업 소개",
                            "operationStartDate": "2030-06-01",
                            "operationEndDate": "2030-06-02",
                            "bookingOpensAt": "2030-06-01T21:00:00+09:00",
                            "maxCompanions": 2,
                            "status": "UPCOMING",
                            "timeSlots": [
                              {"slotId":"41003","startsAt":"2030-06-01T23:30:00+09:00","endsAt":"2030-06-02T00:30:00+09:00"},
                              {"slotId":"41004","startsAt":"2030-06-02T00:30:00+09:00","endsAt":"2030-06-02T01:30:00+09:00"}
                            ]
                          }
                        }
                        """, JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @CsvSource({"0,3600,0,OPEN", "-1,0,0,SOLD_OUT", "-1,3600,2,SOLD_OUT"})
    void computesStatusAtBookingAndSlotBoundaries(long opensOffset, long slotOffset, int booked,
                                                  String expectedStatus) throws Exception {
        insertPopup("ENABLED", NOW.plusSeconds(opensOffset), ENDS_AT);
        insertSlot(41003, NOW.plusSeconds(slotOffset), NOW.plusSeconds(slotOffset + 3600), booked);

        mvc.perform(get("/api/popups/{popupId}", POPUP_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(expectedStatus));
    }

    @Test
    void returnsAnEmptySlotListWhenNoSlotsAreRegistered() throws Exception {
        insertPopup("ENABLED", NOW.minusSeconds(1), ENDS_AT);

        mvc.perform(get("/api/popups/{popupId}", POPUP_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeSlots").isArray())
                .andExpect(jsonPath("$.data.timeSlots").isEmpty())
                .andExpect(jsonPath("$.data.status").value("SOLD_OUT"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "-1", "0", "9223372036854775808"})
    void rejectsInvalidIdsWithTheCommonErrorContract(String invalidId) throws Exception {
        mvc.perform(get("/api/popups/{popupId}", invalidId))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").isString())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("popupId"))
                .andExpect(jsonPath("$.fieldErrors[0].reason").isNotEmpty());
    }

    @ParameterizedTest
    @CsvSource({"missing,false", "DISABLED,false", "ENABLED,true"})
    void returnsTheSameNotFoundContractForMissingHiddenAndEndedPopups(String visibility, boolean ended)
            throws Exception {
        if (!visibility.equals("missing")) {
            insertPopup(visibility, NOW.minusSeconds(3600), ended ? NOW : ENDS_AT);
        }

        mvc.perform(get("/api/popups/{popupId}", POPUP_ID))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("POPUP_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("찾을 수 없는 팝업이에요."))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void documentsDetailAndErrorHeadersInThePopupGroup() throws Exception {
        mvc.perform(get("/v3/api-docs/popup"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/popups'].get").exists())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}'].get.responses['200'].content['application/json']")
                        .exists())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}'].get.responses['400'].headers['Cache-Control']")
                        .exists())
                .andExpect(jsonPath("$.paths['/api/popups/{popupId}'].get.responses['404'].headers['Cache-Control']")
                        .exists());
    }

    private void insertPopup(String visibility, Instant opensAt, Instant endsAt) {
        jdbc.sql("""
                INSERT INTO popups (id, owner_id, name, location, description, operation_start_date,
                                    operation_ends_at, booking_opens_at, max_companions, visibility)
                VALUES (?, ?, '팝업 이름', '서울', '팝업 소개', '2030-06-01', ?, FROM_UNIXTIME(?), 2, ?)
                """).params(POPUP_ID, OWNER_ID, LocalDateTime.ofInstant(endsAt, ZoneOffset.UTC),
                opensAt.getEpochSecond(), visibility).update();
    }

    private void insertSlot(long id, Instant start, Instant end, int booked) {
        jdbc.sql("""
                INSERT INTO popup_slots (id, popup_id, starts_at, ends_at, capacity, booked_count)
                VALUES (?, ?, FROM_UNIXTIME(?), FROM_UNIXTIME(?), 2, ?)
                """).params(id, POPUP_ID, start.getEpochSecond(), end.getEpochSecond(), booked).update();
    }
}
