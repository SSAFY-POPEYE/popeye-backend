package com.popeye.backend.queue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class QueueSchedulingTests {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(QueueSynchronizer.Schedule.class)
            .withBean(QueueSynchronizer.class, () -> mock(QueueSynchronizer.class))
            .withPropertyValues("popeye.queue.independent=true", "popeye.queue.sync-ms=50");

    @Test
    void syncRunsByDefaultWithoutTheReportWorker() {
        runner.run(context -> verify(context.getBean(QueueSynchronizer.class), timeout(2000).atLeast(2)).runOnce());
    }

    @Test
    void disablingSyncDoesNotStartAQueueScheduler() {
        runner.withPropertyValues("popeye.queue.sync-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(TaskScheduler.class));
    }
}
