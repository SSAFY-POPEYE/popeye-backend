package com.popeye.backend.member;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

class AccessTokenVerifierTests extends LoginContractSupport {
    // Reflection is limited to the agreed, not-yet-implemented boundary. Missing verification
    // fails an assertion; it must not make the entire repository uncompilable or pass rejection tests.
    record Verifier(Object target, Method method) {
        void verify(String token) throws Throwable {
            try {
                if (Boolean.FALSE.equals(method.invoke(target, token)))
                    throw new IllegalArgumentException("Token rejected");
            } catch (InvocationTargetException exception) { throw exception.getCause(); }
        }
    }

    static Verifier verifier(ApplicationContext context) {
        Object bean = context.getBeansOfType(Object.class).values().stream()
                .filter(value -> org.springframework.aop.support.AopUtils.getTargetClass(value)
                        .getSimpleName().equals("AccessTokenVerifier"))
                .findFirst().orElse(null);
        assertNotNull(bean, "Required AccessTokenVerifier bean is not implemented");
        Method method = assertDoesNotThrow(() -> org.springframework.aop.support.AopUtils.getTargetClass(bean)
                .getDeclaredMethod("verify", String.class));
        method.setAccessible(true);
        return new Verifier(bean, method);
    }

    @Test
    void acceptsValidRs256Token() {
        // Given
        String token = signedToken(claims());
        contextRunner().run(context -> {
            var verifier = verifier(context);
            // When / Then
            assertDoesNotThrow(() -> verifier.verify(token));
        });
    }

    static Stream<Arguments> invalidClaims() {
        return Stream.of(Arguments.of("sub", ""), Arguments.of("sub", 42), Arguments.of("sub", null),
                Arguments.of("sub", "not-a-member-id"), Arguments.of("iss", "other-issuer"),
                Arguments.of("aud", "other-api"), Arguments.of("iat", "not-a-number"),
                Arguments.of("exp", "not-a-number"), Arguments.of("iat", 1.5), Arguments.of("exp", 1.5),
                Arguments.of("jti", "not-a-uuid"), Arguments.of("jti", 42), Arguments.of("aud", 42));
    }

    @ParameterizedTest @MethodSource("invalidClaims")
    void rejectsIncorrectClaimTypesAndValues(String field, Object value) {
        // Given
        var claims = claims();
        claims.put(field, value);
        expectRejection(signedToken(claims));
    }

    @ParameterizedTest @ValueSource(strings = {"sub", "iss", "aud", "iat", "exp", "jti"})
    void rejectsEveryMissingRequiredClaim(String field) {
        // Given
        var claims = claims();
        claims.remove(field);
        expectRejection(signedToken(claims));
    }

    @ParameterizedTest @ValueSource(strings = {"none", "HS256", "RS512"})
    void rejectsAlgorithmsOtherThanRs256(String algorithm) {
        // Given / When / Then
        expectRejection(signedToken(Map.of("alg", algorithm, "typ", "JWT"), claims(), KEYS));
    }

    @ParameterizedTest @ValueSource(strings = {"entry", "", "jwt"})
    void rejectsWrongTokenType(String type) {
        // Given / When / Then
        expectRejection(signedToken(Map.of("alg", "RS256", "typ", type), claims(), KEYS));
    }

    @ParameterizedTest @ValueSource(strings = {"alg", "typ"})
    void rejectsMissingRequiredHeader(String field) {
        // Given
        var header = new java.util.LinkedHashMap<String, Object>(Map.of("alg", "RS256", "typ", "JWT"));
        header.remove(field);
        // When / Then
        expectRejection(signedToken(header, claims(), KEYS));
    }

    @Test
    void rejectsUnsignedNoneToken() {
        // Given
        String signed = signedToken(Map.of("alg", "none", "typ", "JWT"), claims(), KEYS);
        String unsigned = signed.substring(0, signed.lastIndexOf('.') + 1);
        // When / Then
        expectRejection(unsigned);
    }

    @Test
    void rejectsOtherKeyAndTamperedPayload() {
        // Given
        String otherKey = signedToken(Map.of("alg", "RS256", "typ", "JWT"), claims(), keyPair("RSA", 2048));
        String original = signedToken(claims());
        var changed = claims();
        changed.put("sub", "99");
        String changedToken = signedToken(changed);
        String tampered = changedToken.substring(0, changedToken.lastIndexOf('.') + 1)
                + original.substring(original.lastIndexOf('.') + 1);
        // When / Then
        expectRejection(otherKey);
        expectRejection(tampered);
    }

    @ParameterizedTest @ValueSource(strings = {"", "not-a-token", "a.b", "a.b.c.d", "a.b.c"})
    void rejectsMalformedTokens(String token) {
        // Given / When / Then
        expectRejection(token);
    }

    @ParameterizedTest @ValueSource(ints = {29, 30})
    void enforcesExpirationSkewBoundary(int secondsAfterExpiration) {
        // Given
        String token = signedToken(claims());
        Clock clock = Clock.fixed(NOW.plusSeconds(TEST_TTL_SECONDS + secondsAfterExpiration), ZoneOffset.UTC);
        contextRunner(clock).run(context -> {
            var verifier = verifier(context);
            // When / Then
            if (secondsAfterExpiration == 29) assertDoesNotThrow(() -> verifier.verify(token));
            else assertThrows(RuntimeException.class, () -> verifier.verify(token));
        });
    }

    @ParameterizedTest @ValueSource(ints = {30, 31})
    void enforcesFutureIssuedAtSkewBoundary(int secondsInFuture) {
        // Given
        var claims = claims();
        claims.put("iat", NOW.plusSeconds(secondsInFuture).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(secondsInFuture + TEST_TTL_SECONDS).getEpochSecond());
        String token = signedToken(claims);
        contextRunner().run(context -> {
            var verifier = verifier(context);
            // When / Then
            if (secondsInFuture == 30) assertDoesNotThrow(() -> verifier.verify(token));
            else assertThrows(RuntimeException.class, () -> verifier.verify(token));
        });
    }

    @ParameterizedTest @ValueSource(ints = {0, -1})
    void rejectsExpirationNotAfterIssuedAt(int difference) {
        // Given
        var claims = claims();
        claims.put("exp", NOW.plusSeconds(difference).getEpochSecond());
        expectRejection(signedToken(claims));
    }

    private void expectRejection(String token) {
        contextRunner().run(context -> {
            var verifier = verifier(context);
            // When / Then
            assertThrows(RuntimeException.class, () -> verifier.verify(token));
        });
    }
}
