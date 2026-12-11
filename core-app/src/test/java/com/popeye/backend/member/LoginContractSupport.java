package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.popeye.backend.PopeyeBackendApplication;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.mock;

/** Provisional implementation wiring is centralized here; values are TEST policy only. */
abstract class LoginContractSupport {
    static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    static final long TEST_TTL_SECONDS = 120;
    static final JsonMapper JSON = new JsonMapper();
    static final KeyPair KEYS = keyPair("RSA", 2048);
    static final Path KEY_DIRECTORY = keyDirectory();
    static final Path PRIVATE_KEY = writePem("private.pem", "PRIVATE KEY", KEYS.getPrivate().getEncoded());
    static final Path PUBLIC_KEY = writePem("public.pem", "PUBLIC KEY", KEYS.getPublic().getEncoded());
    static final String EXCLUDED_DATABASE = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration";

    @DynamicPropertySource
    static void loginProperties(DynamicPropertyRegistry properties) {
        properties.add("popeye.auth.private-key-path", () -> PRIVATE_KEY.toString());
        properties.add("popeye.auth.public-key-path", () -> PUBLIC_KEY.toString());
        properties.add("popeye.auth.access-token-ttl", () -> "120s");
        properties.add("popeye.auth.max-concurrent-logins", () -> "1");
    }

    static ApplicationContextRunner contextRunner() {
        return contextRunner(CLOCK);
    }

    static ApplicationContextRunner contextRunner(Clock clock) {
        return new ApplicationContextRunner()
                .withInitializer(new org.springframework.boot.test.context.ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PopeyeBackendApplication.class)
                .withBean(JdbcClient.class, () -> mock(JdbcClient.class))
                .withInitializer(context -> context.addBeanFactoryPostProcessor(factory ->
                        factory.registerSingleton("applicationClock", clock)))
                .withPropertyValues("spring.autoconfigure.exclude=" + EXCLUDED_DATABASE,
                        "popeye.auth.private-key-path=" + PRIVATE_KEY,
                        "popeye.auth.public-key-path=" + PUBLIC_KEY,
                        "popeye.auth.access-token-ttl=120s", "popeye.auth.max-concurrent-logins=1");
    }

    static KeyPair keyPair(String algorithm, int bits) {
        try {
            var generator = KeyPairGenerator.getInstance(algorithm);
            generator.initialize(bits);
            return generator.generateKeyPair();
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot generate test key", exception);
        }
    }

    static Path writePem(String filename, String label, byte[] bytes) {
        try {
            Path path = KEY_DIRECTORY.resolve(filename);
            String base64 = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(bytes);
            Files.writeString(path, "-----BEGIN " + label + "-----\n" + base64
                    + "\n-----END " + label + "-----\n", StandardCharsets.US_ASCII);
            path.toFile().deleteOnExit();
            return path;
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot write temporary test key", exception);
        }
    }

    private static Path keyDirectory() {
        try {
            Path path = Files.createTempDirectory("popeye-api02-keys-");
            path.toFile().deleteOnExit();
            return path;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    static Map<String, Object> claims() {
        var claims = new LinkedHashMap<String, Object>();
        claims.put("sub", "42");
        claims.put("iss", "popeye-auth");
        claims.put("aud", "popeye-api");
        claims.put("iat", NOW.getEpochSecond());
        claims.put("exp", NOW.plusSeconds(TEST_TTL_SECONDS).getEpochSecond());
        claims.put("jti", UUID.randomUUID().toString());
        return claims;
    }

    static String signedToken(Map<String, Object> header, Map<String, Object> claims, KeyPair keys) {
        try {
            var encoder = Base64.getUrlEncoder().withoutPadding();
            String content = encoder.encodeToString(JSON.writeValueAsBytes(header)) + "."
                    + encoder.encodeToString(JSON.writeValueAsBytes(claims));
            var signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(keys.getPrivate());
            signer.update(content.getBytes(StandardCharsets.US_ASCII));
            return content + "." + encoder.encodeToString(signer.sign());
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    static String signedToken(Map<String, Object> claims) {
        return signedToken(Map.of("alg", "RS256", "typ", "JWT"), claims, KEYS);
    }
}
