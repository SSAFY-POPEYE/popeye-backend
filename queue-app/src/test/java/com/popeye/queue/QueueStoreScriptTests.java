package com.popeye.queue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.StaticScriptSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** REQ-QUEUE-PERF-001 / #87. This intentionally fixes the loading strategy as well as the unchanged Lua text. */
class QueueStoreScriptTests {
    @Test void constructorKeepsTheExactUtf8LuaTextAsAStaticStringScript() throws Exception {
        // Given
        String expected;
        try (var input = new ClassPathResource("queue.lua").getInputStream()) {
            expected = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        var settings = new QueueSettings("http://127.0.0.1", "script-test-only", 2, 2, 2,
                null, null, null, null, null, false);
        // When: construction must eagerly read the production resource without contacting Redis or core.
        var store = new QueueStore(mock(StringRedisTemplate.class), mock(CoreQueueClient.class), settings);
        var script = assertInstanceOf(DefaultRedisScript.class, ReflectionTestUtils.getField(store, "script"));
        // Then: text equality alone would also pass for setLocation, so require an immutable text source.
        assertAll(
                () -> assertEquals(expected, script.getScriptAsString()),
                () -> assertEquals(String.class, script.getResultType()),
                () -> assertInstanceOf(StaticScriptSource.class, ReflectionTestUtils.getField(script, "scriptSource"),
                        "Keep Lua text in memory; do not restore file-backed setLocation loading"));
    }
}
