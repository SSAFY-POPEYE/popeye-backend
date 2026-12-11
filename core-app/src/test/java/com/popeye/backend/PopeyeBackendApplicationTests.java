package com.popeye.backend;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class PopeyeBackendApplicationTests {

    @Autowired
    @Qualifier("applicationClock")
    private Clock applicationClock;

    @Autowired
    private Clock defaultClock;

    @Test
    void exposesUtcClockWithoutReplacingTheExistingDefaultClock() {
        assertThat(applicationClock.getZone()).isEqualTo(ZoneOffset.UTC);
        assertThat(defaultClock.getZone()).isEqualTo(ZoneId.of("Asia/Seoul"));
    }

}
