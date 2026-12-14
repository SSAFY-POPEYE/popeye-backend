package com.popeye.queue.common;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared UTC clock for queue authentication and subsequent queue business logic. */
@Configuration(proxyBeanMethods = false)
class ClockConfig {
    @Bean("applicationClock")
    Clock applicationClock() {
        return Clock.systemUTC();
    }
}
