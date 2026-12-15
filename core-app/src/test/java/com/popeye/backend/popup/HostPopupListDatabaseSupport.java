package com.popeye.backend.popup;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Fixture helpers only. Concrete database tests use rollback transactions on an isolated MySQL schema. */
abstract class HostPopupListDatabaseSupport extends HostPopupListContractSupport {
    @Autowired JdbcClient jdbc;
    long owner;
    long other;

    @BeforeEach
    void createMembers() {
        owner = member();
        other = member();
    }

    long member() {
        String email = "api16-" + UUID.randomUUID() + "@example.test";
        var key = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO users (email,password_hash,name,birth_date,gender,phone) "
                + "VALUES (?,'fixture','API16 Member','2000-01-01','UNDISCLOSED','01000000000')")
                .param(email).update(key, "id");
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    long popup(long member, String visibility, Instant opens, Instant ends, Instant created) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO popups (owner_id,name,location,description,operation_start_date,
                    operation_ends_at,booking_opens_at,max_companions,visibility,created_at)
                VALUES (?,'API16 Popup','Seoul','Private description',?,?,FROM_UNIXTIME(?),2,?,FROM_UNIXTIME(?))
                """)
                .param(member).param(LocalDate.parse("2030-05-30"))
                .param(LocalDateTime.ofInstant(ends, ZoneOffset.UTC)).param(epoch(opens))
                .param(visibility).param(epoch(created)).update(key, "id");
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    long popup(long member) {
        return popup(member, "ENABLED", NOW.plusSeconds(86400), NOW.plusSeconds(3 * 86400), NOW);
    }

    void slot(long popup, Instant starts, Instant ends, int capacity, int booked) {
        jdbc.sql("INSERT INTO popup_slots (popup_id,starts_at,ends_at,capacity,booked_count) "
                + "VALUES (?,FROM_UNIXTIME(?),FROM_UNIXTIME(?),?,?)")
                .param(popup).param(epoch(starts)).param(epoch(ends)).param(capacity).param(booked).update();
    }

    static BigDecimal epoch(Instant value) {
        return BigDecimal.valueOf(value.getEpochSecond()).add(BigDecimal.valueOf(value.getNano(), 9));
    }

    JsonNode data(long member, int page, int size) throws Exception {
        MvcResult result = list(member, page, size).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.code").value("HOST_POPUP_LIST")).andReturn();
        assertNull(result.getRequest().getSession(false));
        var json = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals(2, json.size(), "Only code and data belong at the top level");
        assertEquals(6, json.get("data").size(), "items and all five pagination fields are required");
        for (var item : json.get("data").get("items")) {
            assertEquals(8, item.size(), "Management items include createdAt in addition to the public fields");
            assertTrue(item.path("createdAt").isString());
            assertDoesNotThrow(() -> java.time.OffsetDateTime.parse(item.path("createdAt").asString()));
            assertTrue(List.of("UPCOMING", "OPEN", "SOLD_OUT", "ENDED").contains(item.get("status").asString()));
        }
        return json.get("data");
    }

    static List<String> ids(JsonNode data) {
        var ids = new java.util.ArrayList<String>();
        for (var item : data.get("items")) {
            assertTrue(item.get("popupId").isString());
            ids.add(item.get("popupId").asString());
        }
        return ids;
    }

    static void page(JsonNode data, int page, int size, long total, long pages, boolean next) {
        assertEquals(page, data.get("page").asInt());
        assertEquals(size, data.get("size").asInt());
        assertEquals(total, data.get("totalElements").asLong());
        assertEquals(pages, data.get("totalPages").asLong());
        assertEquals(next, data.get("hasNext").asBoolean());
    }

    List<List<Map<String, Object>>> snapshot() {
        return List.of(
                jdbc.sql("SELECT * FROM popups WHERE owner_id=? ORDER BY id").param(owner).query().listOfRows(),
                jdbc.sql("SELECT s.* FROM popup_slots s JOIN popups p ON p.id=s.popup_id WHERE p.owner_id=? ORDER BY s.id")
                        .param(owner).query().listOfRows(),
                jdbc.sql("SELECT * FROM popup_create_requests WHERE owner_id=? ORDER BY idempotency_key")
                        .param(owner).query().listOfRows());
    }
}
