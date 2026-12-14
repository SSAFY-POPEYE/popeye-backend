package com.popeye.auth;

import java.util.Arrays;
import java.util.List;
import jakarta.servlet.DispatcherType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/** HTTP mechanics shared by both apps. Each app owns its route policy. */
public final class JwtHttpSecurity {
    private JwtHttpSecurity() {}

    public static SecurityFilterChain build(HttpSecurity http, JwtTokenVerifier verifier, String allowedOrigins,
                                           RequestMatcher publicRoutes, RequestMatcher protectedRoutes) throws Exception {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::strip).filter(origin -> !origin.isEmpty()).toList());
        cors.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Entry-Token"));
        cors.setExposedHeaders(List.of("Retry-After"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);

        return http.cors(config -> config.configurationSource(source))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(config -> config
                        // Keep container error handling after the initial request was authorized.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(publicRoutes).permitAll()
                        .requestMatchers(protectedRoutes).authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(config -> config
                        .authenticationEntryPoint((request, response, exception) -> AuthenticationErrors.unauthorized(response))
                        .accessDeniedHandler((request, response, exception) -> AuthenticationErrors.forbidden(response)))
                .addFilterBefore(new BearerAuthenticationFilter(verifier, publicRoutes), AnonymousAuthenticationFilter.class)
                .build();
    }
}
