package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Loads external PKCS#8/SPKI PEM once; never includes key contents in diagnostics. */
final class JwtPemKeys {
    private JwtPemKeys() {}

    static RSAPublicKey publicKey(String path) {
        try {
            var key = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(read(path, "PUBLIC KEY")));
            requireSize(key.getModulus().bitLength());
            return key;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Invalid JWT RSA public key configuration");
        }
    }

    static RSAPrivateKey privateKey(String path) {
        try {
            var key = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(read(path, "PRIVATE KEY")));
            requireSize(key.getModulus().bitLength());
            return key;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Invalid JWT RSA private key configuration");
        }
    }

    static void requirePair(RSAPrivateKey privateKey, RSAPublicKey publicKey) {
        try {
            byte[] challenge = "popeye-jwt-key-pair".getBytes(StandardCharsets.US_ASCII);
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(challenge);
            byte[] signed = signature.sign();
            signature.initVerify(publicKey);
            signature.update(challenge);
            if (!signature.verify(signed)) throw new IllegalArgumentException("JWT RSA keys do not match");
        } catch (GeneralSecurityException exception) {
            throw new IllegalArgumentException("Invalid JWT RSA key pair configuration");
        }
    }

    private static byte[] read(String location, String label) throws java.io.IOException {
        if (location == null || location.isBlank()) throw new IllegalArgumentException("JWT key path is required");
        String pem = Files.readString(Path.of(location), StandardCharsets.US_ASCII).strip();
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        if (!pem.startsWith(begin) || !pem.endsWith(end)) throw new IllegalArgumentException("Invalid PEM container");
        String body = pem.substring(begin.length(), pem.length() - end.length()).replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }

    private static void requireSize(int bits) {
        if (bits < 2048) throw new IllegalArgumentException("JWT RSA keys require at least 2048 bits");
    }
}
