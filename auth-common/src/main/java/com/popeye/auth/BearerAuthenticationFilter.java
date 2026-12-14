package com.popeye.auth;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

final class BearerAuthenticationFilter extends OncePerRequestFilter {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) ([^\\s,]+)");
    private final JwtTokenVerifier verifier;
    private final RequestMatcher publicRoutes;

    BearerAuthenticationFilter(JwtTokenVerifier verifier, RequestMatcher publicRoutes) {
        this.verifier = verifier;
        this.publicRoutes = publicRoutes;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return publicRoutes.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        MemberPrincipal identity;
        try {
            var headers = Collections.list(request.getHeaders("Authorization"));
            if (headers.size() != 1) throw new IllegalArgumentException();
            var bearer = BEARER.matcher(headers.getFirst());
            if (!bearer.matches()) throw new IllegalArgumentException();
            identity = verifier.verify(bearer.group(1));
        } catch (IllegalArgumentException exception) {
            SecurityContextHolder.clearContext();
            AuthenticationErrors.unauthorized(response);
            return;
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(identity, null, List.of()));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
