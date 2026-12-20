package com.popeye.backend.member;

import com.popeye.auth.JwtHttpSecurity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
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
    SecurityFilterChain coreAuthentication(HttpSecurity http, AccessTokenVerifier verifier,
            @Value("${popeye.auth.cors.allowed-origins:}") String allowedOrigins) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults().basePath(API_PREFIX);
        var operationalPaths = PathPatternRequestMatcher.withDefaults();
        var publicRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/auth/signup"), paths.matcher(HttpMethod.POST, "/auth/login"),
                paths.matcher(HttpMethod.GET, "/popups"), paths.matcher(HttpMethod.GET, "/popups/{id}"),
                paths.matcher(HttpMethod.GET, "/server-time"),
                paths.matcher(HttpMethod.POST, "/client-errors"),
                // Preserve current documentation and health access; deployment exposure is separate.
                operationalPaths.matcher(HttpMethod.GET, "/swagger-ui.html"),
                operationalPaths.matcher(HttpMethod.GET, "/swagger-ui/**"),
                operationalPaths.matcher(HttpMethod.GET, "/v3/api-docs/**"),
                operationalPaths.matcher(HttpMethod.GET, "/actuator/health"),
                operationalPaths.matcher(HttpMethod.GET, "/actuator/health/**"),
                // Scraped by Prometheus inside the deployment network; the public proxy blocks /actuator.
                operationalPaths.matcher(HttpMethod.GET, "/actuator/prometheus"));
        var protectedRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.GET, "/members/me/reservations"), paths.matcher(HttpMethod.GET, "/reservations/{id}"),
                paths.matcher(HttpMethod.GET, "/admin/reports"),
                paths.matcher(HttpMethod.GET, "/admin/reports/{reportId}"),
                paths.matcher(HttpMethod.POST, "/admin/reports/{reportId}/ai-analysis"),
                paths.matcher(HttpMethod.POST, "/admin/reports"),
                paths.matcher(HttpMethod.GET, "/host/popups"), paths.matcher(HttpMethod.POST, "/host/popups"),
                paths.matcher(HttpMethod.GET, "/host/popups/{id}"),
                paths.matcher(HttpMethod.GET, "/popups/{id}/time-slots"),
                paths.matcher(HttpMethod.POST, "/popups/{id}/reservations"));
        return JwtHttpSecurity.build(http, verifier, allowedOrigins, publicRoutes, protectedRoutes);
    }
}
