package com.popeye.backend.member;

import java.time.Clock;
import com.popeye.auth.JwtTokenVerifier;
import com.popeye.auth.MemberPrincipal;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Keeps the core verifier boundary while sharing verification with queue-app. */
@Component
class AccessTokenVerifier extends JwtTokenVerifier {
    AccessTokenVerifier(@Qualifier("applicationClock") Clock clock,
                        @Value("${popeye.auth.public-key-path}") String publicKeyPath) {
        super(clock, publicKeyPath);
    }

    @Override
    public MemberPrincipal verify(String encoded) {
        // Existing immutable verifier tests require this method to be declared here.
        return super.verify(encoded);
    }
}
