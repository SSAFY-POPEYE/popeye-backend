package com.popeye.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/** A separate, fail-closed chain: browser JWTs never grant access to service operations. */
public final class InternalServiceSecurity {
    public static final String HEADER = "X-Internal-Secret";

    private InternalServiceSecurity() {}

    public static SecurityFilterChain build(HttpSecurity http, String path, String secret) throws Exception {
        return http.securityMatcher(path).csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(config -> config.anyRequest().permitAll())
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws java.io.IOException, ServletException {
                        var headers = Collections.list(request.getHeaders(HEADER));
                        if (secret == null || secret.isBlank() || headers.size() != 1
                                || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),
                                        headers.getFirst().getBytes(StandardCharsets.UTF_8))) {
                            AuthenticationErrors.forbidden(response);
                            return;
                        }
                        response.setHeader("Cache-Control", "no-store");
                        chain.doFilter(request, response);
                    }
                }, AuthorizationFilter.class).build();
    }
}
