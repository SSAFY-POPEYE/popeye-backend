package com.popeye.backend.popup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PopupListApiTests {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final long OWNER_ID = 31001;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    // 운영 종료 제외, 예약 상태, 오픈 시각·ID 정렬과 마지막 페이지 이후 응답을 검증한다.
    @Test
    void sortsByBookingOpeningTimeAndIdBeforePaginating() throws Exception {
        LocalDate today = LocalDate.now(SEOUL);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String expectedOpenAt = now.minusSeconds(86400).atZone(SEOUL).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        insertOwner();
        insertPopup(99, "예약 예정", today, now.plusSeconds(86400));
        insertPopup(102, "매진", today, now.minusSeconds(86400));
        insertPopup(101, "예약 중", today, now.minusSeconds(86400));
        insertPopup(100, "운영 종료", today.minusDays(2), now.minusSeconds(432000));
        insertSlot(101, 2, 1);
        insertSlot(102, 2, 2);

        mvc.perform(get("/popups").param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].popupId").value(101))
                .andExpect(jsonPath("$.content[0].name").value("예약 중"))
                .andExpect(jsonPath("$.content[0].place").value("서울"))
                .andExpect(jsonPath("$.content[0].startDate").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.content[0].endDate").value(today.toString()))
                .andExpect(jsonPath("$.content[0].openAt").value(expectedOpenAt))
                .andExpect(jsonPath("$.content[0].status").value("OPEN"))
                .andExpect(jsonPath("$.content[1].popupId").value(102))
                .andExpect(jsonPath("$.content[1].status").value("SOLD_OUT"))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalPages").value(2));

        mvc.perform(get("/popups").param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].popupId").value(99))
                .andExpect(jsonPath("$.content[0].status").value("SCHEDULED"))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.totalPages").value(2));

        mvc.perform(get("/popups").param("page", "2").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    // 팝업이 없는 DB에서는 기본 페이지 정보와 빈 배열을 반환한다.
    @Test
    void returnsAnEmptyArrayAndDefaultPaginationWhenNoPopupsExist() throws Exception {
        mvc.perform(get("/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    // 음수 페이지, 0 크기, 소수, 문자 입력은 해당 필드의 400 오류로 반환한다.
    @ParameterizedTest
    @CsvSource({"page,-1", "size,0", "page,1.5", "size,abc"})
    void rejectsInvalidPagination(String parameter, String value) throws Exception {
        mvc.perform(get("/popups").param(parameter, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(parameter));
    }

    private void insertOwner() {
        jdbc.sql("""
                INSERT INTO users (id, email, password_hash, name, birth_date, gender, phone)
                VALUES (?, 'popup-list@example.test', 'fixture', '등록자', '2000-01-01', 'UNDISCLOSED', '01000000000')
                """).param(OWNER_ID).update();
    }

    private void insertPopup(long id, String name, LocalDate endDate, Instant opensAt) {
        jdbc.sql("""
                INSERT INTO popups (id, owner_id, name, location, description,
                                    operation_start_date, operation_end_date, booking_opens_at, max_companions)
                VALUES (?, ?, ?, '서울', '팝업 소개', ?, ?, FROM_UNIXTIME(?), 2)
                """).params(id, OWNER_ID, name, endDate.minusDays(1), endDate, opensAt.getEpochSecond()).update();
    }

    private void insertSlot(long popupId, int capacity, int bookedCount) {
        jdbc.sql("""
                INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
                VALUES (?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL 1 HOUR, ?, ?)
                """).params(popupId, capacity, bookedCount).update();
    }
}
