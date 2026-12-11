package com.popeye.backend.common;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ClockConfig {

    // Keep the existing default Clock during migration. New consumers opt in with a qualifier.
    @Bean(defaultCandidate = false)
    Clock applicationClock() {
        return Clock.systemUTC();
    }
}
