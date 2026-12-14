package com.popeye.auth;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Reads a public key at startup. No signing keys or storage dependencies. */
public final class RsaPublicKeys {
    private RsaPublicKeys() {}

    public static RSAPublicKey read(String location) {
        try {
            if (location == null || location.isBlank()) throw new IllegalArgumentException();
            String pem = Files.readString(Path.of(location), StandardCharsets.US_ASCII).strip();
            String begin = "-----BEGIN PUBLIC KEY-----";
            String end = "-----END PUBLIC KEY-----";
            if (!pem.startsWith(begin) || !pem.endsWith(end)) throw new IllegalArgumentException();
            String body = pem.substring(begin.length(), pem.length() - end.length()).replaceAll("\\s", "");
            var key = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(body)));
            if (key.getModulus().bitLength() < 2048) throw new IllegalArgumentException();
            return key;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Invalid JWT RSA public key configuration");
        }
    }
}
