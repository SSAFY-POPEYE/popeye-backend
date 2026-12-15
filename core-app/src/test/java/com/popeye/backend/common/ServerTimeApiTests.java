package com.popeye.backend.common;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.autoconfigure.exclude="
        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
        + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
@AutoConfigureMockMvc
class ServerTimeApiTests {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JdbcClient jdbc;

    @TestBean(name = "applicationClock", methodName = "mockClock", enforceOverride = true)
    private Clock clock;

    static Clock mockClock() {
        Clock clock = mock(Clock.class);
        when(clock.withZone(any(ZoneId.class))).thenAnswer(invocation -> Clock.system(invocation.getArgument(0)));
        return clock;
    }

    @BeforeEach
    void clearClockInvocations() {
        clearInvocations(clock);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-20T04:59:50Z, 2026-12-20T13:59:50.000+09:00",
        "2026-12-19T14:59:59.999999Z, 2026-12-19T23:59:59.999+09:00",
        "2026-12-19T15:00:00.123456Z, 2026-12-20T00:00:00.123+09:00"
    })
    void returnsUncachedPublicTimeWithSeoulOffsetAndMilliseconds(String instant, String expected) throws Exception {
        when(clock.instant()).thenReturn(Instant.parse(instant));

        mvc.perform(get("/api/server-time"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {"code":"SERVER_TIME","data":{"serverTime":"%s"}}
                        """.formatted(expected), JsonCompareMode.STRICT));
    }

    @Test
    void readsTheApplicationClockAgainForEachRequest() throws Exception {
        when(clock.instant()).thenReturn(
                Instant.parse("2026-12-20T05:00:00Z"), Instant.parse("2026-12-20T05:00:01Z"));

        mvc.perform(get("/api/server-time"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.serverTime").value("2026-12-20T14:00:00.000+09:00"));
        mvc.perform(get("/api/server-time"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.serverTime").value("2026-12-20T14:00:01.000+09:00"));
        verify(clock, times(2)).instant();
    }

    @Test
    void documentsThePublicEndpointAndNoStoreHeaderInTheCommonGroup() throws Exception {
        String operation = "$.paths['/api/server-time'].get";
        String response = operation + ".responses['200']";

        mvc.perform(get("/v3/api-docs/common"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(operation + ".security").doesNotExist())
                .andExpect(jsonPath(response + ".headers['Cache-Control'].schema.example").value("no-store"))
                .andExpect(jsonPath(response + ".content['application/json'].examples.serverTime.value.code")
                        .value("SERVER_TIME"))
                .andExpect(jsonPath(response + ".content['application/json'].examples.serverTime.value.data.serverTime")
                        .value("2026-12-20T13:59:50.000+09:00"))
                .andExpect(jsonPath("$.components.schemas.ServerTimeData.properties.serverTime.format")
                        .value("date-time"));
    }
}
