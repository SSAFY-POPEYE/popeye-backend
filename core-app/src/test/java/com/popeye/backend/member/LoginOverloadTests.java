package com.popeye.backend.member;

import java.sql.ResultSet;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.autoconfigure.exclude=" + LoginContractSupport.EXCLUDED_DATABASE)
@AutoConfigureMockMvc
class LoginOverloadTests extends LoginContractSupport {
    @Autowired MockMvc mvc;
    @MockitoBean JdbcClient jdbc;
    @MockitoSpyBean PasswordHash passwords;
    @MockitoSpyBean AccessTokenIssuer tokens;
    private static final String BODY = "{\"email\":\"member@example.test\",\"password\":\"Example!123\"}";

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void prepareStoredMember() throws Exception {
        var statement = mock(JdbcClient.StatementSpec.class);
        var row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(42L);
        when(row.getString("password_hash")).thenReturn("fixture-hash");
        when(row.getString("name")).thenReturn("Member");
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.param(anyString(), any())).thenReturn(statement);
        doAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(0);
            var mapped = mock(JdbcClient.MappedQuerySpec.class);
            Object member = mapper.mapRow(row, 0);
            when(mapped.optional()).thenReturn(Optional.of(member));
            return mapped;
        }).when(statement).query(any(RowMapper.class));
    }

    @ParameterizedTest @ValueSource(strings = {"success", "authentication-failure", "exception"})
    void rejectsExcessRequestsAndReleasesOnlyAcquiredSlotAfterEveryOutcome(String outcome) throws Exception {
        // Given: limit=1, the first request holds its slot in password verification.
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.getAndIncrement() == 0) {
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS), "Test must release the held request");
                if (outcome.equals("exception")) throw new IllegalStateException("Simulated hashing failure");
                return !outcome.equals("authentication-failure");
            }
            return true;
        }).when(passwords).matches("Example!123", "fixture-hash");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> mvc.perform(post("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON).content(BODY)).andReturn().getResponse().getStatus());
            try {
                boolean reached = entered.await(5, TimeUnit.SECONDS);
                if (!reached && first.isDone()) first.get(1, TimeUnit.SECONDS);
                assertTrue(reached, "First request must reach password verification");
                // When: repeated rejected requests must not release or enlarge the occupied slot.
                for (int i = 0; i < 2; i++) {
                    var excess = executor.submit(() -> mvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON).content(BODY)).andReturn().getResponse());
                    var response = excess.get(2, TimeUnit.SECONDS);
                    // Then
                    assertEquals(503, response.getStatus());
                    assertEquals("", response.getContentAsString());
                    assertNull(response.getHeader("Retry-After"));
                    verify(jdbc, times(1)).sql(anyString());
                    verify(passwords, times(1)).matches(anyString(), anyString());
                    verify(tokens, never()).issue(anyLong());
                }
                mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
                verify(jdbc, times(1)).sql(anyString());
            } finally {
                release.countDown();
            }
            if (outcome.equals("exception")) {
                assertThrows(java.util.concurrent.ExecutionException.class, () -> first.get(5, TimeUnit.SECONDS));
            } else {
                assertEquals(outcome.equals("success") ? 200 : 401, first.get(5, TimeUnit.SECONDS));
            }
            // Then: every acquired-slot termination permits a subsequent valid request.
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isOk());
        } finally {
            release.countDown();
        }
    }
}
