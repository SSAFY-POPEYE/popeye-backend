package com.popeye.backend.queue;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A small pool reserved for queue synchronization, so reservations that occupy the main pool cannot
 * delay the admission lease. It is not a default candidate: every other component, and Spring Boot's
 * own auto-configuration, keeps using the main pool.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "popeye.queue.independent", havingValue = "true")
class QueueSyncPoolConfiguration {
    static final String NAME = "queueSyncDataSource";

    @Bean(name = NAME, defaultCandidate = false)
    HikariDataSource queueSyncDataSource(DataSourceProperties properties) {
        var pool = properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
        pool.setPoolName("queue-sync");
        // The synchronizer is single-threaded and uses one connection at a time; the second is a spare.
        pool.setMaximumPoolSize(2);
        // Fail well inside the lease so that the next run can retry.
        pool.setConnectionTimeout(2000);
        return pool;
    }
}
