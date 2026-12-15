package com.popeye.backend.member;

import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class AccessTokenIssuer {
    private final JsonMapper json = new JsonMapper();
    private final Clock clock;
    private final RSAPrivateKey key;
    private final long ttlSeconds;

    AccessTokenIssuer(@Qualifier("applicationClock") Clock clock,
            @Value("${popeye.auth.private-key-path}") String privateKeyPath,
            @Value("${popeye.auth.public-key-path}") String publicKeyPath,
            @Value("${popeye.auth.access-token-ttl}") String configuredTtl) {
        this.clock = clock;
        Duration ttl = DurationStyle.detectAndParse(configuredTtl);
        if (ttl.isNegative() || ttl.isZero() || ttl.getNano() != 0) {
            throw new IllegalArgumentException("popeye.auth.access-token-ttl requires positive whole seconds");
        }
        this.ttlSeconds = ttl.getSeconds();
        this.key = JwtPemKeys.privateKey(privateKeyPath);
        JwtPemKeys.requirePair(key, JwtPemKeys.publicKey(publicKeyPath));
    }

    long ttlSeconds() {
        return ttlSeconds;
    }

    String issue(long memberId) {
        if (memberId < 1) throw new IllegalArgumentException("Member ID must be positive");
        long issuedAt = clock.instant().getEpochSecond();
        var claims = Map.of("sub", Long.toString(memberId), "iss", "popeye-auth", "aud", "popeye-api",
                "iat", issuedAt, "exp", Math.addExact(issuedAt, ttlSeconds), "jti", UUID.randomUUID().toString());
        var token = new JWSObject(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(),
                new Payload(json.writeValueAsString(claims)));
        try {
            token.sign(new RSASSASigner(key));
            return token.serialize();
        } catch (JOSEException exception) {
            throw new IllegalStateException("Cannot sign access token", exception);
        }
    }
}
