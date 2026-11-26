package io.flowwallet.custody.protocol;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.flowwallet.custody.protocol.Envelope.SignatureEntry;

/**
 * Vérification des signatures d'une enveloppe.
 *
 * <p>Règle « un objet, un signataire » : l'appelant fournit les clés inscrites dans la
 * configuration pour le signataire ; chacune doit avoir signé, et aucune autre clé ne doit avoir
 * signé. Aujourd'hui une personne a une clé ; demain deux (ECDSA et ML-DSA), sans changer de
 * format.
 */
public final class EnvelopeVerifier {

    private EnvelopeVerifier() {
    }

    private record Registered(String alg, PublicKey key) {
    }

    /**
     * Vérifie une enveloppe déjà lue.
     *
     * @param envelope enveloppe rendue par {@link EnvelopeCodec#parse(byte[])}
     * @param keys clés inscrites pour le signataire
     * @param expectedTyp type attendu, ou {@code null} pour ne pas le contrôler
     * @throws ProtocolException avec le code du premier contrôle qui échoue
     */
    public static void verify(Envelope envelope, List<KeyEntry> keys, String expectedTyp) throws ProtocolException {
        if (expectedTyp != null && !expectedTyp.equals(envelope.typ())) {
            throw new ProtocolException(ErrorCode.ENV_TYPE_UNEXPECTED);
        }

        Map<String, Registered> registered = new LinkedHashMap<>();
        for (KeyEntry key : keys) {
            try {
                byte[] raw = Base64Url.decode(key.pub());
                registered.put(Hashes.sha256Hex(raw), new Registered(key.alg(), Es256.publicKey(raw)));
            } catch (IllegalArgumentException e) {
                throw new ProtocolException(ErrorCode.ENV_KEY_INVALID, e.getMessage(), e);
            }
        }

        Set<String> signed = new HashSet<>();
        for (SignatureEntry signature : envelope.signatures()) {
            Registered key = registered.get(signature.kid());
            if (key == null) {
                throw new ProtocolException(ErrorCode.ENV_KEY_UNKNOWN, signature.kid());
            }
            if (!key.alg().equals(signature.alg())) {
                throw new ProtocolException(ErrorCode.ENV_ALG_MISMATCH);
            }
            signed.add(signature.kid());
        }
        if (!signed.containsAll(registered.keySet())) {
            throw new ProtocolException(ErrorCode.ENV_KEY_MISSING);
        }

        for (SignatureEntry signature : envelope.signatures()) {
            // Entrée de signature JWS : ASCII(en-tête protégé) || '.' || ASCII(contenu), en base64url.
            byte[] signingInput = (signature.protectedB64() + "." + envelope.payloadB64())
                    .getBytes(StandardCharsets.US_ASCII);
            if (!Es256.verify(registered.get(signature.kid()).key(), signingInput, signature.signature())) {
                throw new ProtocolException(ErrorCode.ENV_SIG_INVALID);
            }
        }
    }

    /** Lit puis vérifie : la forme la plus courante. */
    public static Envelope open(byte[] data, List<KeyEntry> keys, String expectedTyp) throws ProtocolException {
        Envelope envelope = EnvelopeCodec.parse(data);
        verify(envelope, keys, expectedTyp);
        return envelope;
    }
}
