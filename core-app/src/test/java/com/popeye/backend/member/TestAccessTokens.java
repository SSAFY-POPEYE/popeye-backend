package com.popeye.backend.member;

import org.springframework.context.ApplicationContext;

/** Issues real access tokens for HTTP tests outside the member package. */
public final class TestAccessTokens {

    private TestAccessTokens() {
    }

    public static String bearer(ApplicationContext context, long memberId) {
        return "Bearer " + context.getBean(AccessTokenIssuer.class).issue(memberId);
    }
}
