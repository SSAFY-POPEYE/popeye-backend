package com.popeye.backend.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springdoc.core.models.GroupedOpenApi;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    /** Operations that need login reference this scheme with @SecurityRequirement. */
    static final String BEARER_AUTH = "bearerAuth";

    @Bean
    OpenAPI popeyeOpenApi() {
        return new OpenAPI().info(new Info().title("POP-EYE API").version("1.0")
                .description("POP-EYE 서비스의 API 문서입니다. 각 API의 요청 형식과 응답, 오류 코드를 안내합니다."))
                .components(new Components().addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                        .description("로그인 API가 발급한 액세스 토큰을 Authorization: Bearer {토큰} 헤더로 보냅니다.")));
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
                .pathsToMatch("/popups", "/popups/{popupId}")
                .build();
    }

    @Bean
    GroupedOpenApi reservationApiGroup() {
        return GroupedOpenApi.builder()
                .group("reservation")
                .pathsToMatch("/reservations/{reservationId}", "/members/me/reservations")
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
