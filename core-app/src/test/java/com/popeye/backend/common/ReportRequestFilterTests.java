package com.popeye.backend.common;

import com.popeye.web.ReportRequestFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class ReportRequestFilterTests {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ReportRequestFilter filter = new ReportRequestFilter(meters, "ticket", "/queue/tickets");

    @Test
    void countsOnlyPublicApiFailuresInTheReportIncludingTicket503() throws Exception {
        var api = meters.get("popeye.http.server.errors").tag("scope", "api").counter();
        assertThat(api.count()).isZero();

        respond("/internal/queue/committed", 500);
        respond("/internal/queue/reservations/committed", 503);
        respond("/actuator/health", 503);
        respond("/api-other", 500);
        assertThat(api.count()).isZero();
        assertThat(meters.get("popeye.http.server.errors").tag("scope", "other").counter().count()).isEqualTo(4);

        respond("/api/popups/1/queue/tickets", 503);
        respond("/api/popups", 500);
        assertThat(api.count()).isEqualTo(2);
    }

    @Test
    void ticketRejectionCountsOnly503OnTheTicketRoute() throws Exception {
        var unavailable = meters.get("popeye.api.unavailable").tag("operation", "ticket").counter();
        assertThat(unavailable.count()).isZero();

        for (int status : new int[]{201, 401, 404, 409, 500, 502, 504}) {
            respond("/api/popups/1/queue/tickets", status);
        }
        respond("/api/auth/login", 503);
        assertThat(unavailable.count()).isZero();

        respond("/api/popups/1/queue/tickets", 503);
        assertThat(unavailable.count()).isEqualTo(1);
        assertThat(meters.get("popeye.api.requests").counters().stream()
                .mapToDouble(counter -> counter.count()).sum()).isEqualTo(8);
    }

    private void respond(String path, int status) throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", path), response,
                (request, ignored) -> response.setStatus(status));
    }
}
