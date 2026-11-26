package io.flowwallet.custody.protocol;

import java.util.List;

import io.flowwallet.custody.protocol.JsonValue.JsonObject;

/**
 * Enveloppe lue et contrôlée dans sa forme par {@link EnvelopeCodec#parse(byte[])}.
 *
 * <p>Les signatures restent à vérifier par {@link EnvelopeVerifier}. Les octets du contenu sont
 * gardés tels qu'ils ont été signés : ce sont eux que l'on stocke, que l'on affiche et dont on
 * calcule l'empreinte.
 *
 * @param payloadB64 contenu en base64url, tel qu'il figure dans l'enveloppe
 * @param payloadBytes octets exacts du contenu
 * @param payload contenu lu en JSON strict
 * @param signatures signatures, dans l'ordre de l'enveloppe
 */
public record Envelope(String payloadB64, byte[] payloadBytes, JsonObject payload, List<SignatureEntry> signatures) {

    /**
     * Une signature de l'enveloppe.
     *
     * @param alg algorithme annoncé par l'en-tête protégé
     * @param kid identifiant de la clé annoncé par l'en-tête protégé
     * @param protectedB64 en-tête protégé en base64url, tel qu'il a été signé
     * @param signature octets de la signature
     */
    public record SignatureEntry(String alg, String kid, String protectedB64, byte[] signature) {
    }

    public Envelope {
        signatures = List.copyOf(signatures);
    }

    /** Type de l'objet ({@code typ}). */
    public String typ() {
        return payload.string("typ");
    }

    /** Identifiant du signataire ({@code signer}). */
    public String signer() {
        return payload.string("signer");
    }

    /** Empreinte par laquelle les autres objets citent celui-ci : SHA-256 du contenu. */
    public String contentHash() {
        return Hashes.sha256Hex(payloadBytes);
    }
}
