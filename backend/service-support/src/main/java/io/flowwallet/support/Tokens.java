package io.flowwallet.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/** Jetons d'accès : lecture de l'en-tête, comparaison en temps constant, tirage. */
public final class Tokens {

    private static final String BEARER = "Bearer ";

    private Tokens() {
    }

    /** Le jeton d'un en-tête {@code Authorization: Bearer <jeton>}, ou {@code null}. */
    public static String bearer(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER)) {
            return null;
        }
        return authorizationHeader.substring(BEARER.length());
    }

    /** Compare deux jetons en temps constant, sur leurs empreintes. */
    public static boolean matches(String presented, String expected) {
        return presented != null && expected != null && MessageDigest.isEqual(sha256(presented), sha256(expected));
    }

    /** SHA-256 d'un jeton, en hexadécimal : c'est sous cette forme qu'un jeton de session se range. */
    public static String sha256Hex(String token) {
        return HexFormat.of().formatHex(sha256(token));
    }

    /** Tire un jeton de 32 octets, en hexadécimal. */
    public static String random(SecureRandom random) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
