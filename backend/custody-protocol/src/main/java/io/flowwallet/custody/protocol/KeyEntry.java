package io.flowwallet.custody.protocol;

/**
 * Clé publique inscrite dans la configuration pour une personne.
 *
 * @param alg algorithme de signature (aujourd'hui {@code ES256} seulement)
 * @param pub clé publique en base64url ; pour ES256, le point non compressé de 65 octets
 */
public record KeyEntry(String alg, String pub) {

    /**
     * Identifiant de la clé : SHA-256 des octets de la clé publique, en hexadécimal.
     *
     * @throws IllegalArgumentException si {@code pub} n'est pas du base64url canonique
     */
    public String kid() {
        return Hashes.sha256Hex(Base64Url.decode(pub));
    }
}
