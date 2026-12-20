package com.popeye.backend.queue;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** REQ-QUEUE-CONTEXT-001 / #83: real MVC binding and repository query selection, without a database fixture. */
class QueueContextApiTests {
    private static final long MEMBER = 42;
    private static final long POPUP = 73;
    private static final String TICKET = "f9018f8b-d357-425f-a33a-08abdc202ae6";
    private JdbcClient jdbc;
    private MockMvc mvc;

    @BeforeEach void setUp() {
        jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        when(jdbc.sql(startsWith("SELECT generation, running"))
                .query(org.mockito.ArgumentMatchers.<RowMapper<QueueControlRepository.Control>>any()).single())
                .thenReturn(new QueueControlRepository.Control("generation-83", true));
        when(jdbc.sql(contains("FROM popups WHERE")).param("id", POPUP)
                .query(org.mockito.ArgumentMatchers.<RowMapper<QueueControlRepository.Popup>>any()).optional())
                .thenReturn(Optional.of(new QueueControlRepository.Popup(Long.toString(POPUP),
                        Instant.parse("2030-06-01T00:00:00Z"), Instant.parse("2030-06-02T00:00:00Z"), true)));
        mvc = MockMvcBuilders.standaloneSetup(new QueueInternalController(new QueueControlRepository(jdbc, Clock.systemUTC(), 30))).build();
        clearInvocations(jdbc);
    }

    @Test void contextWithoutMemberReturnsPopupAndControlWithoutQueryingReservations() throws Exception {
        // Given / When
        mvc.perform(get("/internal/queue/context").param("popupId", Long.toString(POPUP)))
                // Then: null reservation is part of the internal contract, rather than an omitted property.
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.control.generation").value("generation-83"))
                .andExpect(jsonPath("$.control.running").value(true))
                .andExpect(jsonPath("$.claimProcessingSeconds").value(30))
                .andExpect(jsonPath("$.popup.popupId").value(Long.toString(POPUP)))
                .andExpect(jsonPath("$.reservation").value(nullValue()))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"reservation\":null")));
        verify(jdbc, times(1)).sql(contains("FROM popups WHERE"));
        verify(jdbc, times(1)).sql(startsWith("SELECT generation, running"));
        verify(jdbc, never()).sql(contains("FROM reservations"));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void contextWithMemberPreservesExistingReservationLookup(boolean reserved) throws Exception {
        // Given
        when(jdbc.sql(contains("FROM reservations")).param("member", MEMBER).param("popup", POPUP)
                .query(org.mockito.ArgumentMatchers.<RowMapper<QueueControlRepository.Reservation>>any()).optional())
                .thenReturn(reserved ? Optional.of(new QueueControlRepository.Reservation("91", TICKET)) : Optional.empty());
        clearInvocations(jdbc);
        // When
        var result = mvc.perform(get("/internal/queue/context").param("popupId", Long.toString(POPUP))
                .param("memberId", Long.toString(MEMBER)))
                // Then
                .andExpect(status().isOk()).andExpect(jsonPath("$.popup.popupId").value(Long.toString(POPUP)));
        if (reserved) result.andExpect(jsonPath("$.reservation.reservationId").value("91"))
                .andExpect(jsonPath("$.reservation.ticketId").value(TICKET));
        else result.andExpect(jsonPath("$.reservation").value(nullValue()));
        verify(jdbc, times(1)).sql(contains("FROM reservations"));
    }

    @Test void popupIdRemainsRequired() throws Exception {
        // Given / When / Then
        mvc.perform(get("/internal/queue/context").param("memberId", Long.toString(MEMBER)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(jdbc);
    }
}
