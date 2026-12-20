package com.popeye.backend.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springdoc.core.models.GroupedOpenApi;

import static com.popeye.web.ApiRoutingConfiguration.API_PREFIX;

@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    OpenAPI popeyeOpenApi() {
        return new OpenAPI().components(new Components().addSecuritySchemes(BEARER_AUTH,
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .info(new Info().title("POP-EYE API").version("1.0")
                .description("POP-EYE 서비스의 API 문서입니다. 각 API의 요청 형식과 응답, 오류 코드를 안내합니다."));
    }

    @Bean
    GroupedOpenApi authApiGroup() {
        return GroupedOpenApi.builder()
                .group("auth")
                .pathsToMatch(API_PREFIX + "/auth/signup", API_PREFIX + "/auth/login")
                .build();
    }

    @Bean
    GroupedOpenApi popupApiGroup() {
        return GroupedOpenApi.builder()
                .group("popup")
                .pathsToMatch(API_PREFIX + "/popups", API_PREFIX + "/popups/{popupId}",
                        API_PREFIX + "/popups/{popupId}/time-slots", API_PREFIX + "/host/popups",
                        API_PREFIX + "/host/popups/{popupId}")
                .build();
    }

    @Bean
    GroupedOpenApi reservationApiGroup() {
        return GroupedOpenApi.builder()
                .group("reservation")
                .pathsToMatch(API_PREFIX + "/popups/{popupId}/reservations",
                        API_PREFIX + "/reservations/{reservationId}", API_PREFIX + "/members/me/reservations")
                .build();
    }

    @Bean
    GroupedOpenApi adminApiGroup() {
        return GroupedOpenApi.builder().group("admin")
                .pathsToMatch(API_PREFIX + "/admin/reports", API_PREFIX + "/admin/reports/{reportId}",
                        API_PREFIX + "/admin/reports/{reportId}/ai-analysis")
                .build();
    }

    @Bean
    GroupedOpenApi commonApiGroup() {
        return GroupedOpenApi.builder()
                .group("common")
                .pathsToMatch(API_PREFIX + "/server-time", API_PREFIX + "/client-errors")
                .build();
    }
}
