package com.popeye.auth;

import java.security.Principal;

/** Identity derived only from a verified access-token subject. */
public record MemberPrincipal(long memberId) implements Principal {
    public MemberPrincipal {
        if (memberId < 1) throw new IllegalArgumentException("Member ID must be positive");
    }

    @Override
    public String getName() {
        return Long.toString(memberId);
    }
}
