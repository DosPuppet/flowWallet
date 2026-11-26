package io.flowwallet.custody.protocol;

import java.util.Base64;

/** Base64url strict (RFC 4648 §5) : sans remplissage, forme canonique seulement. */
public final class Base64Url {

    private Base64Url() {
    }

    /** Encode sans caractère de remplissage « = ». */
    public static String encode(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    /**
     * Décode un texte base64url.
     *
     * <p>Sont refusés : un caractère hors alphabet, le remplissage « = », une longueur
     * impossible et des bits de fin non nuls. Deux textes différents ne donnent ainsi jamais
     * les mêmes octets.
     *
     * @throws IllegalArgumentException si le texte n'est pas la forme canonique
     */
    public static byte[] decode(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean inAlphabet = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!inAlphabet) {
                throw new IllegalArgumentException("base64url : caractère hors alphabet");
            }
        }
        if (text.length() % 4 == 1) {
            throw new IllegalArgumentException("base64url : longueur impossible");
        }
        byte[] data = Base64.getUrlDecoder().decode(text);
        if (!encode(data).equals(text)) {
            throw new IllegalArgumentException("base64url : forme non canonique");
        }
        return data;
    }
}
