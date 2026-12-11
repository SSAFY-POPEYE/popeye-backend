package com.popeye.backend.member;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SignupConfiguration {
    @Bean
    Clock signupClock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }
}
