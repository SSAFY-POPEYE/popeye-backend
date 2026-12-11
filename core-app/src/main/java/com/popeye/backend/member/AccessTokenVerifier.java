package com.popeye.backend.member;

import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class AccessTokenVerifier {
    private static final long CLOCK_SKEW_SECONDS = 30;
    private final JsonMapper json = new JsonMapper();
    private final RSAPublicKey key;
    private final Clock clock;

    AccessTokenVerifier(@Qualifier("applicationClock") Clock clock,
                        @Value("${popeye.auth.public-key-path}") String publicKeyPath) {
        this.clock = clock;
        this.key = JwtPemKeys.publicKey(publicKeyPath);
    }

    void verify(String encoded) {
        try {
            var token = JWSObject.parse(encoded);
            var header = token.getHeader();
            if (!JWSAlgorithm.RS256.equals(header.getAlgorithm()) || header.getType() == null
                    || !"JWT".equals(header.getType().toString())
                    || (header.getCriticalParams() != null && !header.getCriticalParams().isEmpty())) {
                throw rejected();
            }
            if (!token.verify(new RSASSAVerifier(key))) throw rejected();
            var claims = json.readTree(token.getPayload().toBytes());
            String subject = stringClaim(claims, "sub");
            if (!subject.matches("[1-9][0-9]*") || Long.parseLong(subject) < 1
                    || !"popeye-auth".equals(stringClaim(claims, "iss"))
                    || !"popeye-api".equals(stringClaim(claims, "aud"))) throw rejected();
            String id = stringClaim(claims, "jti");
            if (!UUID.fromString(id).toString().equals(id)) throw rejected();
            Instant issued = Instant.ofEpochSecond(secondsClaim(claims, "iat"));
            Instant expires = Instant.ofEpochSecond(secondsClaim(claims, "exp"));
            Instant now = clock.instant();
            if (!expires.isAfter(issued) || !now.isBefore(expires.plusSeconds(CLOCK_SKEW_SECONDS))
                    || issued.isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS))) throw rejected();
        } catch (Exception exception) {
            // Do not expose tokens, keys or cryptographic library details in errors.
            throw rejected();
        }
    }

    private static String stringClaim(JsonNode claims, String name) {
        var value = claims.get(name);
        if (value == null || !value.isString() || value.asString().isBlank()) throw rejected();
        return value.asString();
    }

    private static long secondsClaim(JsonNode claims, String name) {
        var value = claims.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) throw rejected();
        return value.asLong();
    }

    private static IllegalArgumentException rejected() {
        return new IllegalArgumentException("Invalid access token");
    }
}
