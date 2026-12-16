package com.popeye.backend.member;

import java.nio.file.Path;
import java.time.Clock;

/** Test-only package bridge to the actual, package-private core token issuer. */
public final class QueueTestTokens {
    private QueueTestTokens() {}
    public static String issue(Clock clock, Path keys, long member) {
        return new AccessTokenIssuer(clock, keys.resolve("private.pem").toString(),
                keys.resolve("public.pem").toString(), "3600s").issue(member);
    }
}
