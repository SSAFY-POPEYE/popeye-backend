package com.popeye.backend.member;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SignupConfiguration {
    @Bean
    Clock signupClock(@Qualifier("applicationClock") Clock applicationClock) {
        return applicationClock.withZone(ZoneId.of("Asia/Seoul"));
    }
}
