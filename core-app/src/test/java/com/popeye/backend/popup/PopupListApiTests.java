package com.popeye.backend.popup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

import com.popeye.backend.popup.dto.PopupSummaryResponse;
import com.popeye.backend.popup.repository.PopupRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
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

    @Autowired
    private PopupRepository popupRepository;

    // 정렬·페이지 이동과 잔여석이 일부만 있거나 오픈 전인 팝업의 예약 상태를 검증한다.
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
        insertSlot(99, 1, 2, 1);
        insertSlot(101, 1, 2, 2);
        insertSlot(101, 2, 2, 1);
        insertSlot(102, 1, 2, 2);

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

    // 종료된 슬롯에만 잔여석이 있으면 운영 중인 팝업은 매진으로 표시한다.
    @Test
    void returnsSoldOutWhenOnlyEndedSlotsHaveRemainingCapacity() throws Exception {
        Instant now = Instant.now();
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(105, "예약 가능한 회차가 없는 팝업", endDate, now.minusSeconds(14400));
        insertSlot(105, -3, 2, 1);
        insertSlot(105, 1, 2, 2);

        mvc.perform(get("/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].popupId").value(105))
                .andExpect(jsonPath("$.content[0].status").value("SOLD_OUT"))
                .andExpect(jsonPath("$.totalPages").value(1));
    }

    // 운영자가 숨긴 팝업과 종료 시각이 지난 팝업을 목록과 페이지 수에서 함께 제외한다.
    @Test
    void excludesDisabledAndEndedPopupsFromContentAndPageCount() throws Exception {
        Instant now = Instant.now();
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        insertOwner();
        insertPopup(110, "운영 중", endDate, now.minusSeconds(3600));
        insertPopup(111, "운영자가 숨긴 팝업", endDate, now.minusSeconds(3600));
        insertPopup(112, "종료 시각 경과", endDate, now.minusSeconds(3600));
        insertPopup(113, "예약 예정", endDate, now.plusSeconds(3600));
        setVisibility(110, "ENABLED", nowUtc.plusHours(2));
        setVisibility(111, "DISABLED", nowUtc.plusHours(2));
        setVisibility(112, "ENABLED", nowUtc.minusMinutes(1));
        setVisibility(113, "ENABLED", nowUtc.plusHours(2));

        mvc.perform(get("/popups").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].popupId").value(110))
                .andExpect(jsonPath("$.content[1].popupId").value(113))
                .andExpect(jsonPath("$.content[1].status").value("SCHEDULED"))
                .andExpect(jsonPath("$.totalPages").value(1));
    }

    // 종료 직전만 노출하고 종료 시각과 같은 순간부터 목록과 건수에서 제외한다.
    @Test
    void excludesPopupsAtTheExactClosingInstant() {
        LocalDateTime now = LocalDateTime.of(2030, 6, 1, 11, 0);
        LocalDate endDate = now.atZone(ZoneOffset.UTC).withZoneSameInstant(SEOUL).toLocalDate();
        Instant opensAt = now.minusDays(1).toInstant(ZoneOffset.UTC);
        insertOwner();
        insertPopup(120, "방금 닫은 팝업", endDate, opensAt);
        insertPopup(121, "지금 닫는 팝업", endDate, opensAt);
        insertPopup(122, "곧 닫는 팝업", endDate, opensAt);
        setVisibility(120, "ENABLED", now.minus(1, ChronoUnit.MICROS));
        setVisibility(121, "ENABLED", now);
        setVisibility(122, "ENABLED", now.plus(1, ChronoUnit.MICROS));

        assertThat(popupRepository.countVisible(now)).isEqualTo(1);
        assertThat(popupRepository.findVisible(now, 20, 0, SEOUL))
                .extracting(PopupSummaryResponse::popupId)
                .containsExactly(122L);
    }

    // DB에 팝업이 있어도 모두 비공개 또는 종료 상태라면 0페이지를 반환한다.
    @Test
    void returnsZeroPagesWhenAllPopupsAreFilteredOut() throws Exception {
        Instant now = Instant.now();
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(130, "운영자가 숨긴 팝업", endDate, now.minusSeconds(3600));
        insertPopup(131, "종료된 팝업", endDate, now.minusSeconds(3600));
        setVisibility(130, "DISABLED", nowUtc.plusHours(1));
        setVisibility(131, "ENABLED", nowUtc.minusHours(1));

        mvc.perform(get("/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    // 같은 오픈 시각의 팝업이 서로 다른 페이지에 있어도 ID순을 유지하고 여분 페이지를 만들지 않는다.
    @Test
    void keepsIdOrderAcrossAnExactPageBoundary() throws Exception {
        Instant opensAt = Instant.now().minusSeconds(3600);
        LocalDate endDate = LocalDate.now(SEOUL).plusDays(1);
        insertOwner();
        insertPopup(141, "두 번째 팝업", endDate, opensAt);
        insertPopup(140, "첫 번째 팝업", endDate, opensAt);

        mvc.perform(get("/popups").param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].popupId").value(140))
                .andExpect(jsonPath("$.totalPages").value(2));

        mvc.perform(get("/popups").param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].popupId").value(141))
                .andExpect(jsonPath("$.totalPages").value(2));

        mvc.perform(get("/popups").param("page", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    // 종료일만 저장한 팝업은 서울 기준 다음 날 자정부터 제외한다.
    @Test
    void defaultsDateOnlyPopupsToMidnightAfterTheirLastOperatingDay() {
        LocalDate endDate = LocalDate.of(2030, 6, 1);
        LocalDateTime midnightInUtc = endDate.plusDays(1).atStartOfDay(SEOUL)
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        insertOwner();
        insertPopup(150, "종료일만 있는 팝업", endDate, midnightInUtc.minusDays(1).toInstant(ZoneOffset.UTC));

        assertThat(popupRepository.countVisible(midnightInUtc.minus(1, ChronoUnit.MICROS))).isEqualTo(1);
        assertThat(popupRepository.countVisible(midnightInUtc)).isZero();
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

    private void setVisibility(long popupId, String status, LocalDateTime endsAt) {
        jdbc.sql("UPDATE popups SET status = ?, operation_ends_at = ? WHERE id = ?")
                .params(status, endsAt, popupId)
                .update();
    }

    private void insertSlot(long popupId, int startsInHours, int capacity, int bookedCount) {
        jdbc.sql("""
                INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
                VALUES (?, CURRENT_TIMESTAMP + INTERVAL ? HOUR, CURRENT_TIMESTAMP + INTERVAL ? HOUR, ?, ?)
                """).params(popupId, startsInHours, startsInHours + 1, capacity, bookedCount).update();
    }
}
