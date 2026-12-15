package com.popeye.backend.popup;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.popeye.backend.popup.repository.PopupRepository;
import com.popeye.backend.popup.repository.PopupRepository.PopupRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PopupListApiTests {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final long OWNER_ID = 31001;
    private static final Instant NOW = Instant.parse("2030-06-01T11:00:00Z");

    @TestBean(name = "applicationClock", methodName = "fixedClock", enforceOverride = true)
    private Clock applicationClock;

    static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PopupRepository popupRepository;

    @Autowired
    private JsonMapper json;

    // 정렬·페이지 이동과 잔여석이 일부만 있거나 오픈 전인 팝업의 예약 상태를 검증한다.
    @Test
    void sortsByBookingOpeningTimeAndIdBeforePaginating() throws Exception {
        Instant now = NOW;
        LocalDate today = now.atZone(SEOUL).toLocalDate();
        String expectedOpenAt = now.minusSeconds(86400).atZone(SEOUL).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        insertOwner();
        insertPopup(99, "예약 예정", today.plusDays(2), now.plusSeconds(86400));
        insertPopup(102, "매진", today, now.minusSeconds(86400));
        insertPopup(101, "예약 중", today, now.minusSeconds(86400));
        insertPopup(100, "운영 종료", today.minusDays(2), now.minusSeconds(432000));
        insertSlot(99, now.plus(25, ChronoUnit.HOURS), 2, 1);
        insertSlot(100, now.minus(3, ChronoUnit.DAYS), 2, 1);
        insertSlot(101, now.plus(1, ChronoUnit.HOURS), 2, 2);
        insertSlot(101, now.plus(2, ChronoUnit.HOURS), 2, 1);
        insertSlot(102, now.plus(1, ChronoUnit.HOURS), 2, 2);

        mvc.perform(get("/api/popups").param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("POPUP_LIST"))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].popupId").isString())
                .andExpect(jsonPath("$.data.items[0].popupId").value("101"))
                .andExpect(jsonPath("$.data.items[0].name").value("예약 중"))
                .andExpect(jsonPath("$.data.items[0].location").value("서울"))
                .andExpect(jsonPath("$.data.items[0].operationStartDate").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.data.items[0].operationEndDate").value(today.toString()))
                .andExpect(jsonPath("$.data.items[0].bookingOpensAt").value(expectedOpenAt))
                .andExpect(jsonPath("$.data.items[0].status").value("OPEN"))
                .andExpect(jsonPath("$.data.items[0].visibility").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].popupId").value("102"))
                .andExpect(jsonPath("$.data.items[1].status").value("SOLD_OUT"))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(true));

        mvc.perform(get("/api/popups").param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].popupId").value("99"))
                .andExpect(jsonPath("$.data.items[0].status").value("UPCOMING"))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(false));

        mvc.perform(get("/api/popups").param("page", "2").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.code").value("POPUP_LIST"))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    // 종료된 슬롯에만 잔여석이 있으면 운영 중인 팝업은 매진으로 표시한다.
    @Test
    void returnsSoldOutWhenOnlyEndedSlotsHaveRemainingCapacity() throws Exception {
        Instant now = NOW;
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(105, "예약 가능한 회차가 없는 팝업", endDate, now.minusSeconds(14400));
        insertSlot(105, now.minus(3, ChronoUnit.HOURS), 2, 1);
        insertSlot(105, now.plus(1, ChronoUnit.HOURS), 2, 2);

        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].popupId").value("105"))
                .andExpect(jsonPath("$.data.items[0].status").value("SOLD_OUT"))
                .andExpect(jsonPath("$.data.totalPages").value(1));
    }

    // 진행 중인 회차에만 잔여석이 있고 이후 회차가 매진이면 팝업은 매진으로 표시한다.
    @Test
    void returnsSoldOutWhenOnlyStartedSlotsHaveRemainingCapacity() throws Exception {
        Instant now = NOW;
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(106, "진행 중인 회차에만 잔여석이 있는 팝업", endDate, now.minus(2, ChronoUnit.HOURS));
        insertSlot(106, now.minus(30, ChronoUnit.MINUTES), 2, 1);
        insertSlot(106, now.plus(1, ChronoUnit.HOURS), 2, 2);

        mvc.perform(get("/api/popups"))
                .andExpectAll(status().isOk(),
                        jsonPath("$.data.items.length()").value(1),
                        jsonPath("$.data.items[0].popupId").value("106"),
                        jsonPath("$.data.items[0].status").value("SOLD_OUT"),
                        jsonPath("$.data.totalPages").value(1));
    }

    // 회차 시작 직전까지 예약할 수 있고 시작 정각부터 잔여석 계산에서 제외한다.
    @ParameterizedTest
    @CsvSource({"1,OPEN", "0,SOLD_OUT", "-1,SOLD_OUT"})
    void excludesSlotsAtAndAfterTheirStartTime(long startOffsetSeconds, String expectedStatus) throws Exception {
        LocalDate endDate = NOW.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(115, "시작 경계 팝업", endDate, NOW.minus(1, ChronoUnit.HOURS));
        insertSlot(115, NOW.plusSeconds(startOffsetSeconds), 2, 1);

        mvc.perform(get("/api/popups"))
                .andExpectAll(status().isOk(),
                        jsonPath("$.data.items.length()").value(1),
                        jsonPath("$.data.items[0].status").value(expectedStatus),
                        jsonPath("$.data.totalPages").value(1));
    }

    // 예약 오픈 정각부터 미래 회차에 잔여석이 있으면 예약 중으로 표시한다.
    @ParameterizedTest
    @CsvSource({"1,UPCOMING", "0,OPEN", "-1,OPEN"})
    void usesTheSameClockAtTheBookingOpeningBoundary(long openingOffsetSeconds, String expectedStatus)
            throws Exception {
        LocalDate endDate = NOW.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(116, "예약 오픈 경계 팝업", endDate, NOW.plusSeconds(openingOffsetSeconds));
        insertSlot(116, NOW.plus(1, ChronoUnit.HOURS), 2, 1);

        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value(expectedStatus));
    }

    // 회차가 없는 공개 팝업도 목록과 전체 건수에 포함하고 상세의 회차는 비운다.
    @ParameterizedTest(name = "bookingHasOpened={0}")
    @ValueSource(booleans = {false, true})
    void includesPublicPopupsWithoutSlotsAndKeepsTheirDetailAccessible(boolean bookingHasOpened) throws Exception {
        Instant now = NOW;
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        Instant opensWithoutSlots = now.plus(bookingHasOpened ? -1 : 1, ChronoUnit.HOURS);
        insertOwner();
        insertPopup(107, "회차가 없는 팝업", endDate, opensWithoutSlots);
        insertPopup(108, "회차가 등록된 팝업", endDate, now.plus(2, ChronoUnit.HOURS));
        insertSlot(108, now.plus(3, ChronoUnit.HOURS), 2, 0);

        mvc.perform(get("/api/popups").param("size", "1"))
                .andExpectAll(status().isOk(),
                        jsonPath("$.data.items.length()").value(1),
                        jsonPath("$.data.items[0].popupId").value("107"),
                        jsonPath("$.data.items[0].status").value(bookingHasOpened ? "SOLD_OUT" : "UPCOMING"),
                        jsonPath("$.data.totalElements").value(2),
                        jsonPath("$.data.totalPages").value(2),
                        jsonPath("$.data.hasNext").value(true));

        mvc.perform(get("/api/popups/107"))
                .andExpectAll(status().isOk(),
                        jsonPath("$.data.timeSlots").isArray(),
                        jsonPath("$.data.timeSlots").isEmpty(),
                        jsonPath("$.data.status").value(bookingHasOpened ? "SOLD_OUT" : "UPCOMING"));
    }

    @ParameterizedTest
    @CsvSource({"1,3600,UPCOMING", "0,3600,OPEN", "-1,0,SOLD_OUT"})
    void returnsTheSameSharedFieldsInListAndDetail(long openingOffset, long slotOffset, String expectedStatus)
            throws Exception {
        LocalDate endDate = NOW.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(109, "목록과 상세의 공통 팝업", endDate, NOW.plusSeconds(openingOffset));
        insertSlot(109, NOW.plusSeconds(slotOffset), 2, 1);

        String listBody = mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value(expectedStatus))
                .andReturn().getResponse().getContentAsString();
        String detailBody = mvc.perform(get("/api/popups/109"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode item = json.readTree(listBody).required("data").required("items").required(0);
        JsonNode detail = json.readTree(detailBody).required("data");
        for (String field : List.of("popupId", "name", "location", "operationStartDate",
                "operationEndDate", "bookingOpensAt", "status")) {
            assertThat(item.required(field)).as(field).isEqualTo(detail.required(field));
        }
    }

    // 운영자가 숨긴 팝업과 종료 시각이 지난 팝업을 목록과 페이지 수에서 함께 제외한다.
    @Test
    void excludesDisabledAndEndedPopupsFromContentAndPageCount() throws Exception {
        Instant now = NOW;
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        insertOwner();
        insertPopup(110, "운영 중", endDate, now.minusSeconds(3600));
        insertPopup(111, "운영자가 숨긴 팝업", endDate, now.minusSeconds(3600));
        insertPopup(112, "종료 시각 경과", endDate, now.minusSeconds(3600));
        insertPopup(113, "예약 예정", endDate, now.plusSeconds(3600));
        insertSlot(110, now.plus(1, ChronoUnit.HOURS), 2, 1);
        insertSlot(111, now.plus(1, ChronoUnit.HOURS), 2, 1);
        insertSlot(112, now.minus(2, ChronoUnit.HOURS), 2, 1);
        insertSlot(113, now.plus(1, ChronoUnit.HOURS), 2, 1);
        setVisibility(110, "ENABLED", nowUtc.plusHours(2));
        setVisibility(111, "DISABLED", nowUtc.plusHours(2));
        setVisibility(112, "ENABLED", nowUtc.minusMinutes(1));
        setVisibility(113, "ENABLED", nowUtc.plusHours(2));

        mvc.perform(get("/api/popups").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].popupId").value("110"))
                .andExpect(jsonPath("$.data.items[1].popupId").value("113"))
                .andExpect(jsonPath("$.data.items[1].status").value("UPCOMING"))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(1));
    }

    // 종료 직전만 노출하고 종료 시각과 같은 순간부터 목록과 건수에서 제외한다.
    @Test
    void excludesPopupsAtTheExactClosingInstant() {
        LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        LocalDate endDate = now.atZone(ZoneOffset.UTC).withZoneSameInstant(SEOUL).toLocalDate();
        Instant opensAt = now.minusDays(1).toInstant(ZoneOffset.UTC);
        insertOwner();
        insertPopup(120, "방금 닫은 팝업", endDate, opensAt);
        insertPopup(121, "지금 닫는 팝업", endDate, opensAt);
        insertPopup(122, "곧 닫는 팝업", endDate, opensAt);
        Instant slotStart = now.minusHours(2).toInstant(ZoneOffset.UTC);
        insertSlot(120, slotStart, 2, 1);
        insertSlot(121, slotStart, 2, 1);
        insertSlot(122, slotStart, 2, 1);
        setVisibility(120, "ENABLED", now.minus(1, ChronoUnit.MICROS));
        setVisibility(121, "ENABLED", now);
        setVisibility(122, "ENABLED", now.plus(1, ChronoUnit.MICROS));

        assertThat(popupRepository.countVisible(NOW)).isEqualTo(1);
        assertThat(popupRepository.findVisible(NOW, 20, 0))
                .extracting(PopupRow::popupId)
                .containsExactly(122L);
    }

    // DB에 팝업이 있어도 모두 비공개 또는 종료 상태라면 0페이지를 반환한다.
    @Test
    void returnsZeroPagesWhenAllPopupsAreFilteredOut() throws Exception {
        Instant now = NOW;
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        LocalDate endDate = now.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(130, "운영자가 숨긴 팝업", endDate, now.minusSeconds(3600));
        insertPopup(131, "종료된 팝업", endDate, now.minusSeconds(3600));
        insertSlot(130, now.plus(1, ChronoUnit.HOURS), 2, 1);
        insertSlot(131, now.minus(2, ChronoUnit.HOURS), 2, 1);
        setVisibility(130, "DISABLED", nowUtc.plusHours(1));
        setVisibility(131, "ENABLED", nowUtc.minusHours(1));

        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.totalPages").value(0));
    }

    // 같은 오픈 시각의 팝업이 서로 다른 페이지에 있어도 ID순을 유지하고 여분 페이지를 만들지 않는다.
    @Test
    void keepsIdOrderAcrossAnExactPageBoundary() throws Exception {
        Instant opensAt = NOW.minusSeconds(3600);
        LocalDate endDate = NOW.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(141, "두 번째 팝업", endDate, opensAt);
        insertPopup(140, "첫 번째 팝업", endDate, opensAt);
        Instant slotStart = opensAt.plus(2, ChronoUnit.HOURS);
        insertSlot(140, slotStart, 2, 1);
        insertSlot(141, slotStart, 2, 1);

        mvc.perform(get("/api/popups").param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].popupId").value("140"))
                .andExpect(jsonPath("$.data.totalPages").value(2));

        mvc.perform(get("/api/popups").param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].popupId").value("141"))
                .andExpect(jsonPath("$.data.totalPages").value(2));

        mvc.perform(get("/api/popups").param("page", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.totalPages").value(2));
    }

    // 종료 시각을 서울로 바꾸고, 정확히 자정에 끝나면 이전 날짜를 마지막 운영일로 반환한다.
    @ParameterizedTest
    @CsvSource({"2030-06-03T14:59:59Z,2030-06-03", "2030-06-03T15:00:00Z,2030-06-03",
            "2030-06-03T15:00:01Z,2030-06-04"})
    void derivesTheLastOperatingDateFromTheExclusiveClosingTime(String endsAt, String expectedEndDate)
            throws Exception {
        insertOwner();
        insertPopup(149, "종료일 파생 팝업", LocalDate.of(2030, 6, 2), NOW.minus(1, ChronoUnit.HOURS));
        setVisibility(149, "ENABLED", LocalDateTime.ofInstant(Instant.parse(endsAt), ZoneOffset.UTC));
        insertSlot(149, NOW.plus(1, ChronoUnit.HOURS), 2, 1);

        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].operationEndDate").value(expectedEndDate));
    }

    // 서울 기준 다음 날 자정에 종료되는 팝업은 그 시각부터 제외한다.
    @Test
    void excludesPopupsAtMidnightAfterTheirLastOperatingDay() {
        LocalDate endDate = LocalDate.of(2030, 6, 1);
        LocalDateTime midnightInUtc = endDate.plusDays(1).atStartOfDay(SEOUL)
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        insertOwner();
        insertPopup(150, "자정에 종료되는 팝업", endDate, midnightInUtc.minusDays(1).toInstant(ZoneOffset.UTC));

        insertSlot(150, midnightInUtc.minusHours(2).toInstant(ZoneOffset.UTC), 2, 1);

        assertThat(popupRepository.countVisible(midnightInUtc.toInstant(ZoneOffset.UTC).minus(1, ChronoUnit.MICROS))).isEqualTo(1);
        assertThat(popupRepository.countVisible(midnightInUtc.toInstant(ZoneOffset.UTC))).isZero();
    }

    // 종료 시각은 서울 기준 운영 시작일 자정보다 늦어야 한다.
    @Test
    void rejectsAClosingTimeAtTheStartOfTheOperationWindow() {
        LocalDate endDate = NOW.atZone(SEOUL).toLocalDate().plusDays(1);
        LocalDateTime startUtc = endDate.minusDays(1).atStartOfDay(SEOUL)
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        insertOwner();
        insertPopup(151, "운영 기간 검증 팝업", endDate, NOW.minus(1, ChronoUnit.HOURS));

        assertThatThrownBy(() -> setVisibility(151, "ENABLED", startUtc))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("ck_popups_operation_window");
    }

    // 공개 상태의 기본값은 ENABLED이고 예약 상태 값은 공개 상태로 저장할 수 없다.
    @Test
    void defaultsVisibilityToEnabledAndRejectsBookingStatuses() {
        LocalDate endDate = NOW.atZone(SEOUL).toLocalDate().plusDays(1);
        insertOwner();
        insertPopup(152, "기본 공개 상태 팝업", endDate, NOW.minus(1, ChronoUnit.HOURS));

        assertThat(jdbc.sql("SELECT visibility FROM popups WHERE id = ?")
                .param(152).query(String.class).single()).isEqualTo("ENABLED");
        assertThatThrownBy(() -> jdbc.sql("UPDATE popups SET visibility = 'OPEN' WHERE id = ?")
                .param(152).update())
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("ck_popups_visibility");
    }

    // 팝업이 없는 DB에서는 기본 페이지 정보와 빈 배열을 반환한다.
    @Test
    void returnsAnEmptyArrayAndDefaultPaginationWhenNoPopupsExist() throws Exception {
        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.totalElements").value(0))
                .andExpect(jsonPath("$.data.totalPages").value(0))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    // 음수 페이지, 0 크기, 소수, 문자 입력은 해당 필드의 400 오류로 반환한다.
    @ParameterizedTest
    @CsvSource({"page,-1", "size,0", "page,1.5", "page,abc", "size,abc"})
    void rejectsInvalidPagination(String parameter, String value) throws Exception {
        mvc.perform(get("/api/popups").param(parameter, value))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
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
        LocalDateTime endsAt = endDate.plusDays(1).atStartOfDay(SEOUL)
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        jdbc.sql("""
                INSERT INTO popups (id, owner_id, name, location, description,
                                    operation_start_date, operation_ends_at, booking_opens_at, max_companions)
                VALUES (?, ?, ?, '서울', '팝업 소개', ?, ?, FROM_UNIXTIME(?), 2)
                """).params(id, OWNER_ID, name, endDate.minusDays(1), endsAt, opensAt.getEpochSecond()).update();
    }

    private void setVisibility(long popupId, String visibility, LocalDateTime endsAt) {
        jdbc.sql("UPDATE popups SET visibility = ?, operation_ends_at = ? WHERE id = ?")
                .params(visibility, endsAt, popupId)
                .update();
    }

    private void insertSlot(long popupId, Instant startsAt, int capacity, int bookedCount) {
        jdbc.sql("""
                INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
                VALUES (?, FROM_UNIXTIME(?), FROM_UNIXTIME(?), ?, ?)
                """).params(popupId, startsAt.getEpochSecond(), startsAt.plus(1, ChronoUnit.HOURS).getEpochSecond(),
                capacity, bookedCount).update();
    }
}
