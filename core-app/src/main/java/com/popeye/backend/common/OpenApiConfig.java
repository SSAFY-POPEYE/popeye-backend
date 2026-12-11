package com.popeye.backend.common;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    @Bean
    OpenAPI authOpenApi() {
        return new OpenAPI().info(new Info().title("POP-EYE API").version("1.0")
                .description("POP-EYE 서비스의 API 문서입니다. 각 API의 요청 형식과 응답, 오류 코드를 안내합니다."));
    }
}
