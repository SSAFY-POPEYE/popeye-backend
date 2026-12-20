package com.popeye.queue;

import java.time.Clock;
import com.popeye.auth.JwtHttpSecurity;
import com.popeye.auth.JwtTokenVerifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

import static com.popeye.web.ApiRoutingConfiguration.API_PREFIX;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableWebSecurity
class HttpAuthenticationConfiguration {
    @Bean
    JwtTokenVerifier accessTokenVerifier(@Qualifier("applicationClock") Clock clock,
            @Value("${popeye.auth.public-key-path}") String publicKeyPath) {
        return new JwtTokenVerifier(clock, publicKeyPath);
    }

    @Bean
    SecurityFilterChain queueAuthentication(HttpSecurity http, JwtTokenVerifier verifier,
            @Value("${popeye.auth.cors.allowed-origins:}") String allowedOrigins) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults().basePath(API_PREFIX);
        var operationalPaths = PathPatternRequestMatcher.withDefaults();
        var publicRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.GET, "/popups/{id}/queue/status"),
                operationalPaths.matcher(HttpMethod.GET, "/actuator/health"),
                operationalPaths.matcher(HttpMethod.GET, "/actuator/health/**"),
                // Scraped by Prometheus inside the deployment network; the public proxy blocks /actuator.
                operationalPaths.matcher(HttpMethod.GET, "/actuator/prometheus"));
        var protectedRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.GET, "/popups/{id}/me"),
                paths.matcher(HttpMethod.POST, "/popups/{id}/queue/tickets"),
                paths.matcher(HttpMethod.POST, "/popups/{id}/entry"),
                paths.matcher(HttpMethod.POST, "/popups/{id}/entry/start"));
        return JwtHttpSecurity.build(http, verifier, allowedOrigins, publicRoutes, protectedRoutes);
    }
}
