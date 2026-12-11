package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.util.UUID;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AccessTokenIssuerTests extends LoginContractSupport {

    @Test
    void issuesVerifiableRs256TokenWithRequiredClaimsAndConfiguredLifetime() {
        // Given
        contextRunner().run(context -> {
            assertNull(context.getStartupFailure());
            var issuer = context.getBean(AccessTokenIssuer.class);
            var decoder = Base64.getUrlDecoder();
            // When
            String token = issuer.issue(42L);
            var segments = token.split("\\.");
            // Then
            assertEquals(3, segments.length);
            var header = JSON.readTree(decoder.decode(segments[0]));
            assertEquals("RS256", header.get("alg").asString());
            assertEquals("JWT", header.get("typ").asString());
            var claims = JSON.readTree(decoder.decode(segments[1]));
            assertEquals("42", claims.get("sub").asString());
            assertEquals("popeye-auth", claims.get("iss").asString());
            assertEquals("popeye-api", claims.path("aud").asString());
            assertEquals(NOW.getEpochSecond(), claims.get("iat").asLong());
            assertEquals(NOW.plusSeconds(TEST_TTL_SECONDS).getEpochSecond(), claims.get("exp").asLong());
            assertDoesNotThrow(() -> UUID.fromString(claims.path("jti").asString()));
            assertEquals(6, claims.size(), "No personal data or popup entry claims");
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(KEYS.getPublic());
            signature.update((segments[0] + "." + segments[1]).getBytes(StandardCharsets.US_ASCII));
            assertTrue(signature.verify(decoder.decode(segments[2])));
            assertNotEquals(token, issuer.issue(42L));
        });
    }

    @Test
    void repeatsAtSameInstantHaveDifferentUuidAndToken() {
        // Given
        contextRunner().run(context -> {
            var issuer = context.getBean(AccessTokenIssuer.class);
            // When
            String first = issuer.issue(42);
            String second = issuer.issue(42);
            // Then
            var decoder = Base64.getUrlDecoder();
            var firstClaims = JSON.readTree(decoder.decode(first.split("\\.")[1]));
            var secondClaims = JSON.readTree(decoder.decode(second.split("\\.")[1]));
            assertEquals(firstClaims.path("iat"), secondClaims.path("iat"));
            assertNotEquals(firstClaims.path("jti"), secondClaims.path("jti"));
            assertNotEquals(first, second);
        });
    }
}
