package com.popeye.backend.common;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    @Bean
    OpenAPI authOpenApi() {
        return new OpenAPI().info(new Info().title("POP-EYE 회원 인증 API").version("1.0")
                .description("API-01 회원가입과 API-02 로그인. 두 API는 로그인 인증 없이 요청할 수 있습니다."));
    }
}
