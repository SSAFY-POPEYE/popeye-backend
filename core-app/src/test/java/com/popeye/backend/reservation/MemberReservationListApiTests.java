package com.popeye.backend.reservation;

import java.time.Instant;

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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static com.popeye.backend.reservation.ReservationFixtures.MEMBER_ID;
import static com.popeye.backend.reservation.ReservationFixtures.OTHER_MEMBER_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberReservationListApiTests {

    private static final String PATH = "/api/members/me/reservations";
    private static final Instant SLOT_START = Instant.parse("2030-06-02T04:00:00Z");
    private static final Instant RECENT = Instant.parse("2030-06-01T05:00:40Z");
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private ApplicationContext context;

    private ReservationFixtures fixtures;

    @BeforeEach
    void insertMembers() {
        fixtures = new ReservationFixtures(jdbc);
        fixtures.insertMembers();
    }

    @Test
    void pagesOnlyOwnReservationsByNewestFirstWithIdAsTheTiebreaker() throws Exception {
        // Given
        insertReservation(42030, MEMBER_ID, RECENT);
        insertReservation(42031, MEMBER_ID, RECENT);
        insertReservation(42032, MEMBER_ID, RECENT.minusSeconds(1));
        insertReservation(42033, OTHER_MEMBER_ID, RECENT.plusSeconds(1));

        // When / Then
        var first = mvc.perform(get(PATH).param("size", "2").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("MY_RESERVATION_LIST"))
                .andExpect(jsonPath("$.data.items[*].reservationId").value(contains("42031", "42030")))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andReturn().getResponse();
        var detail = mvc.perform(get("/api/reservations/42031").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(JSON.readTree(first.getContentAsString()).at("/data/items/0"))
                .isEqualTo(JSON.readTree(detail.getContentAsString()).at("/data"));

        mvc.perform(get(PATH).param("page", "1").param("size", "2").header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].reservationId").value(contains("42032")))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(false));

        mvc.perform(get(PATH).param("page", "2147483647").param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.page").value(2147483647))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    void returnsAnEmptyFirstPageWhenOnlyAnotherMemberHasAReservation() throws Exception {
        // Given
        insertReservation(42030, OTHER_MEMBER_ID, RECENT);

        // When / Then
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":"MY_RESERVATION_LIST","data":{"items":[],"page":0,"size":20,
                          "totalElements":0,"totalPages":0,"hasNext":false}}
                        """, JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @CsvSource({"page,-1", "page,2147483648", "page,abc", "size,0", "size,101", "size,abc"})
    void rejectsInvalidPaginationWithTheCommonErrorContract(String field, String value) throws Exception {
        // When / Then
        mvc.perform(get(PATH).param(field, value).header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("페이지 조회 조건을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field));
    }

    @Test
    void requiresMemberAuthentication() throws Exception {
        // When / Then
        mvc.perform(get(PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private void insertReservation(long id, long member, Instant createdAt) {
        long popupId = id + 100;
        long slotId = id + 200;
        fixtures.insertPopup(popupId, "팝업", "DISABLED", SLOT_START.plusSeconds(7200));
        fixtures.insertSlot(slotId, popupId, SLOT_START, SLOT_START.plusSeconds(3600));
        fixtures.insertReservation(id, popupId, slotId, member, createdAt);
    }

    private String bearer() {
        return TestAccessTokens.bearer(context, MEMBER_ID);
    }
}
