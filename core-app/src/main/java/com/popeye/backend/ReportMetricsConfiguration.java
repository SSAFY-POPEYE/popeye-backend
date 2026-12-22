package com.popeye.backend;

import com.popeye.web.ReportRequestFilter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class ReportMetricsConfiguration {
    @Bean
    ReportRequestFilter reportRequestFilter(MeterRegistry registry) {
        return new ReportRequestFilter(registry, "reservation", "/reservations");
    }
}
