package com.popeye.backend.common;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springdoc.core.models.GroupedOpenApi;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    @Bean
    OpenAPI popeyeOpenApi() {
        return new OpenAPI().info(new Info().title("POP-EYE API").version("1.0")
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
                .pathsToMatch("/popups", "/popups/{popupId}", "/popups/{popupId}/time-slots")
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
