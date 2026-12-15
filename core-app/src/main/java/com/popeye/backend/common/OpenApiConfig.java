package com.popeye.backend.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springdoc.core.models.GroupedOpenApi;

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
                .pathsToMatch("/auth/signup", "/auth/login")
                .build();
    }

    @Bean
    GroupedOpenApi popupApiGroup() {
        return GroupedOpenApi.builder()
                .group("popup")
                .pathsToMatch("/popups", "/popups/{popupId}", "/popups/{popupId}/time-slots", "/host/popups")
                .build();
    }

    @Bean
    GroupedOpenApi reservationApiGroup() {
        return GroupedOpenApi.builder()
                .group("reservation")
                .pathsToMatch("/popups/{popupId}/reservations", "/reservations/{reservationId}", "/members/me/reservations")
                .build();
    }

    @Bean
    GroupedOpenApi commonApiGroup() {
        return GroupedOpenApi.builder()
                .group("common")
                .pathsToMatch("/server-time")
                .build();
    }
}
