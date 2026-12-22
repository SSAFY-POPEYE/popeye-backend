package com.popeye.web;

import java.io.IOException;
import java.util.regex.Pattern;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/** Pre-register bounded result series so the first scrape can observe zeros. */
public final class ReportRequestFilter extends OncePerRequestFilter implements Ordered {
    private final Pattern route;
    private final Counter success;
    private final Counter rejected;
    private final Counter error;
    private final Counter unavailable;
    private final Counter apiErrors;
    private final Counter otherErrors;

    public ReportRequestFilter(MeterRegistry registry, String operation, String suffix) {
        route = Pattern.compile(ApiRoutingConfiguration.API_PREFIX + "/popups/[^/]+" + Pattern.quote(suffix));
        success = registry.counter("popeye.api.requests", "operation", operation, "result", "success");
        rejected = registry.counter("popeye.api.requests", "operation", operation, "result", "rejected");
        error = registry.counter("popeye.api.requests", "operation", operation, "result", "error");
        unavailable = registry.counter("popeye.api.unavailable", "operation", operation);
        apiErrors = registry.counter("popeye.http.server.errors", "scope", "api");
        otherErrors = registry.counter("popeye.http.server.errors", "scope", "other");
    }

    @Override
    public int getOrder() {
        return -110; // Before the default Spring Security filter chain, including its 401/403 responses.
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean tracked = "POST".equals(request.getMethod()) && route.matcher(request.getRequestURI()).matches();
        int status = 500; // An exception escaping the servlet may still have an uncommitted 200 response.
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } finally {
            if (status >= 500) {
                boolean api = request.getRequestURI().startsWith(ApiRoutingConfiguration.API_PREFIX + "/");
                (api ? apiErrors : otherErrors).increment();
            }
            if (tracked) {
                if (status == 503) unavailable.increment();
                if (status >= 500) error.increment();
                else if (status >= 200 && status < 300) success.increment();
                else rejected.increment();
            }
        }
    }
}
