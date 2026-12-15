package com.popeye.backend.popup;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("seeded-http")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "spring.flyway.enabled=false"})
class PopupSeededHttpTests {

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;
    private static final Clock SEED_CLOCK = Clock.fixed(Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);

    @TestBean(name = "applicationClock", methodName = "seedClock", enforceOverride = true)
    private Clock applicationClock;

    static Clock seedClock() {
        return SEED_CLOCK;
    }

    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @LocalServerPort
    private int port;

    private List<Long> expectedIds;

    @DynamicPropertySource
    static void seededDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("SEEDED_HTTP_DB_URL");
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("Set SEEDED_HTTP_DB_URL to a local MySQL database with the current popup seed migrations.");
        }
        properties.add("spring.datasource.url", () -> url);
    }

    @BeforeEach
    void loadExpectedPopups() {
        boolean seedEndTimesApplied = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM flyway_dev_seed_end_time_history
                    WHERE version = '11' AND type = 'SQL' AND success
                )
                """).query(Boolean.class).single();
        assertThat(seedEndTimesApplied).as("popup seed batches completed").isTrue();

        expectedIds = jdbc.sql("""
                SELECT p.id FROM popups p
                WHERE p.visibility = 'ENABLED' AND p.operation_ends_at > :now
                ORDER BY p.booking_opens_at, p.id
                """)
                .param("now", LocalDateTime.now(applicationClock))
                .query(Long.class)
                .list();

        assertThat(expectedIds).as("visible seed data spans multiple default pages").hasSizeGreaterThan(DEFAULT_SIZE);
    }

    // 파라미터를 생략하면 기본 크기 20으로 첫 페이지를 반환한다.
    @Test
    void returnsFirstPageWithDefaultSize() throws IOException, InterruptedException {
        JsonNode page = getPage("/api/popups", 200);

        assertPageMetadata(page, 0, DEFAULT_SIZE, Math.ceilDiv(expectedIds.size(), DEFAULT_SIZE));
        assertThat(popupIds(page)).containsExactlyElementsOf(expectedIds.subList(0, DEFAULT_SIZE));
    }

    // 페이지 크기 20·25에서 정렬된 목록 전체와 마지막 페이지 이후의 빈 응답을 확인한다.
    @ParameterizedTest(name = "size={0}")
    @ValueSource(ints = {20, 25})
    void returnsSortedPopupsAcrossAllPages(int size) throws IOException, InterruptedException {
        int totalPages = Math.ceilDiv(expectedIds.size(), size);
        Set<String> statuses = new HashSet<>();

        for (int number = 0; number < totalPages; number++) {
            JsonNode page = getPage("/api/popups?page=" + number + "&size=" + size, 200);
            assertPageMetadata(page, number, size, totalPages);
            assertThat(popupIds(page)).as("page=%s, size=%s", number, size).containsExactlyElementsOf(
                    expectedIds.subList(number * size, Math.min((number + 1) * size, expectedIds.size())));
            page.required("data").required("items").forEach(popup -> statuses.add(popup.required("status").asString()));
        }

        JsonNode beyondLast = getPage("/api/popups?page=" + totalPages + "&size=" + size, 200);
        assertPageMetadata(beyondLast, totalPages, size, totalPages);
        assertThat(popupIds(beyondLast)).isEmpty();
        // 시드에 남은 자리라도 슬롯이 이미 시작했으면 검증 시각에 따라 매진으로 표시될 수 있다.
        assertThat(statuses).contains("OPEN", "UPCOMING")
                .isSubsetOf("OPEN", "UPCOMING", "SOLD_OUT");
    }

    // 존재하지 않는 큰 페이지는 요청한 페이지 번호와 실제 전체 페이지 수를 유지한다.
    @ParameterizedTest(name = "page={0}")
    @ValueSource(ints = {10_000, Integer.MAX_VALUE})
    void returnsEmptyContentForLargePageNumbers(int pageNumber) throws IOException, InterruptedException {
        JsonNode page = getPage("/api/popups?page=" + pageNumber + "&size=20", 200);

        assertPageMetadata(page, pageNumber, 20, Math.ceilDiv(expectedIds.size(), 20));
        assertThat(popupIds(page)).isEmpty();
    }

    // 최대 페이지 크기를 넘긴 요청은 HTTP 400 오류를 반환한다.
    @Test
    void rejectsSizeAboveMaximum() throws IOException, InterruptedException {
        JsonNode error = getPage("/api/popups?size=" + (MAX_SIZE + 1), 400);

        assertThat(error.required("code").asString()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.required("fieldErrors").required(0).required("field").asString()).isEqualTo("size");
    }

    private JsonNode getPage(String path, int expectedStatus) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).as("%s: %s", path, response.body()).isEqualTo(expectedStatus);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return json.readTree(response.body());
    }

    private void assertPageMetadata(JsonNode response, int page, int size, int totalPages) {
        assertThat(response.required("code").asString()).isEqualTo("POPUP_LIST");
        JsonNode data = response.required("data");
        assertThat(data.required("page").asInt()).isEqualTo(page);
        assertThat(data.required("size").asInt()).isEqualTo(size);
        assertThat(data.required("totalPages").asInt()).isEqualTo(totalPages);
        assertThat(data.required("totalElements").asLong()).isEqualTo(expectedIds.size());
        assertThat(data.required("hasNext").asBoolean()).isEqualTo((long) page + 1 < totalPages);
    }

    private List<Long> popupIds(JsonNode page) {
        JsonNode items = page.required("data").required("items");
        assertThat(items.isArray()).isTrue();
        return StreamSupport.stream(items.spliterator(), false)
                .map(popup -> popup.required("popupId"))
                .map(id -> {
                    assertThat(id.isString()).isTrue();
                    return Long.parseLong(id.asString());
                })
                .toList();
    }
}
