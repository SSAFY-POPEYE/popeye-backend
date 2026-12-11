package com.popeye.backend.member;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class LoginKeyConfigurationTests extends LoginContractSupport {
    @BeforeAll
    static void ensureValidBaselineStartsBeforeTestingStartupRejections() {
        contextRunner().run(context -> assertNull(context.getStartupFailure(),
                "Valid baseline must start; unrelated context errors are not key validation Red"));
    }
    @Test
    void loadsTemporaryPkcs8PrivateKeyAndSpkiPublicKey() {
        // Given / When / Then
        contextRunner().run(context -> {
            assertNull(context.getStartupFailure());
            var verifier = AccessTokenVerifierTests.verifier(context);
            assertDoesNotThrow(() -> verifier.verify(context.getBean(AccessTokenIssuer.class).issue(42)));
        });
    }

    @ParameterizedTest @ValueSource(strings = {"private", "public"})
    void refusesMissingKeyFile(String kind) {
        // Given
        Path missing = KEY_DIRECTORY.resolve(UUID.randomUUID() + ".pem");
        // When / Then
        contextRunner().withPropertyValues("popeye.auth." + kind + "-key-path=" + missing)
                .run(context -> assertNotNull(context.getStartupFailure(), "Missing key must stop startup"));
    }

    @ParameterizedTest @ValueSource(strings = {"private", "public"})
    void refusesUnreadableKeyPath(String kind) {
        // Given: a directory cannot be read as a PEM file on any supported OS.
        // When / Then
        contextRunner().withPropertyValues("popeye.auth." + kind + "-key-path=" + KEY_DIRECTORY)
                .run(context -> assertNotNull(context.getStartupFailure(), "Key read failure must stop startup"));
    }

    @ParameterizedTest @ValueSource(strings = {"private", "public"})
    void refusesMalformedPem(String kind) throws Exception {
        // Given
        Path invalid = Files.createTempFile(KEY_DIRECTORY, "malformed-", ".pem");
        Files.writeString(invalid, "-----BEGIN CERTIFICATE-----\ninvalid-base64\n-----END CERTIFICATE-----\n");
        invalid.toFile().deleteOnExit();
        // When / Then
        contextRunner().withPropertyValues("popeye.auth." + kind + "-key-path=" + invalid)
                .run(context -> assertNotNull(context.getStartupFailure(), "Invalid PEM must stop startup"));
    }

    @ParameterizedTest @ValueSource(strings = {"private", "public"})
    void refusesIncorrectPemContainerLabel(String kind) {
        // Given: valid DER bytes with a prohibited PKCS#1/certificate label.
        Path path = kind.equals("private")
                ? writePem("wrong-label-private.pem", "RSA PRIVATE KEY", KEYS.getPrivate().getEncoded())
                : writePem("wrong-label-public.pem", "CERTIFICATE", KEYS.getPublic().getEncoded());
        // When / Then
        contextRunner().withPropertyValues("popeye.auth." + kind + "-key-path=" + path)
                .run(context -> assertNotNull(context.getStartupFailure(), "Require PKCS#8/SPKI PEM labels"));
    }

    @Test
    void refusesNonRsaKeys() {
        // Given
        var ec = keyPair("EC", 256);
        var privateKey = writePem("ec-private.pem", "PRIVATE KEY", ec.getPrivate().getEncoded());
        var publicKey = writePem("ec-public.pem", "PUBLIC KEY", ec.getPublic().getEncoded());
        // When / Then
        contextRunner().withPropertyValues("popeye.auth.private-key-path=" + privateKey,
                        "popeye.auth.public-key-path=" + publicKey)
                .run(context -> assertNotNull(context.getStartupFailure(), "RSA required"));
    }

    @Test
    void refusesRsaKeysSmallerThan2048Bits() {
        // Given
        var weak = keyPair("RSA", 1024);
        var privateKey = writePem("weak-private.pem", "PRIVATE KEY", weak.getPrivate().getEncoded());
        var publicKey = writePem("weak-public.pem", "PUBLIC KEY", weak.getPublic().getEncoded());
        // When / Then
        contextRunner().withPropertyValues("popeye.auth.private-key-path=" + privateKey,
                        "popeye.auth.public-key-path=" + publicKey)
                .run(context -> assertNotNull(context.getStartupFailure(), "Minimum RSA size is 2048"));
    }

    @Test
    void refusesMismatchedRsaKeyPair() {
        // Given
        var other = keyPair("RSA", 2048);
        var publicKey = writePem("other-public.pem", "PUBLIC KEY", other.getPublic().getEncoded());
        // When / Then
        contextRunner().withPropertyValues("popeye.auth.public-key-path=" + publicKey)
                .run(context -> assertNotNull(context.getStartupFailure(), "Mismatched keys must stop startup"));
    }

    @Test
    void sameExternalKeysValidateTokenAfterApplicationReconstruction() {
        // Given
        String[] issued = new String[1];
        contextRunner().run(context -> issued[0] = context.getBean(AccessTokenIssuer.class).issue(42));
        // When / Then
        contextRunner().run(context -> {
            var verifier = AccessTokenVerifierTests.verifier(context);
            assertDoesNotThrow(() -> verifier.verify(issued[0]));
        });
    }

    @Test
    void reusesLoadedKeysWithoutReadingFilesForEveryToken() {
        // Given
        var privateKey = writePem("cached-private.pem", "PRIVATE KEY", KEYS.getPrivate().getEncoded());
        var publicKey = writePem("cached-public.pem", "PUBLIC KEY", KEYS.getPublic().getEncoded());
        contextRunner().withPropertyValues("popeye.auth.private-key-path=" + privateKey,
                        "popeye.auth.public-key-path=" + publicKey).run(context -> {
            assertNull(context.getStartupFailure());
            var verifier = AccessTokenVerifierTests.verifier(context);
            // When: only these test-specific copies are removed after startup.
            Files.delete(privateKey);
            Files.delete(publicKey);
            String token = context.getBean(AccessTokenIssuer.class).issue(42);
            // Then
            assertDoesNotThrow(() -> verifier.verify(token));
        });
    }

    @Test
    void publicKeyOnlyVerifierCanBeConstructed() {
        // Given
        String token = signedToken(claims());
        // This isolates the verifier from the core-app issuer, which must require a private key.
        // When / Then
        Class<?> verifierType = assertDoesNotThrow(() ->
                Class.forName("com.popeye.backend.member.AccessTokenVerifier"), "JWT verifier is not implemented");
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(verifierType)
                .withBean("applicationClock", java.time.Clock.class, () -> CLOCK)
                .withPropertyValues("popeye.auth.public-key-path=" + PUBLIC_KEY)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    var verifier = AccessTokenVerifierTests.verifier(context);
                    assertDoesNotThrow(() -> verifier.verify(token));
                });
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void neverLogsPrivateOrPublicKeyContents(org.springframework.boot.test.system.CapturedOutput output) {
        // Given / When
        contextRunner().run(context -> {
            assertNull(context.getStartupFailure());
            context.getBean(AccessTokenIssuer.class).issue(42);
        });
        // Then: a PEM body line must not occur even if logging adds or preserves line breaks.
        String privateLine = java.util.Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded())
                .substring(0, 64);
        String publicLine = java.util.Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded())
                .substring(0, 64);
        assertFalse(output.toString().contains(privateLine));
        assertFalse(output.toString().contains(publicLine));
    }
}
