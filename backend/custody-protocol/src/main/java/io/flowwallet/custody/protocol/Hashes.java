package io.flowwallet.custody.protocol;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Empreintes SHA-256, rendues en hexadécimal minuscule. */
public final class Hashes {

    private Hashes() {
    }

    /** SHA-256 des octets, en hexadécimal minuscule (64 caractères). */
    public static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 est exigé de toute implémentation du JDK.
            throw new IllegalStateException(e);
        }
    }
}
