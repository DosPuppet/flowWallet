package io.flowwallet.custody.protocol;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import io.flowwallet.custody.protocol.Envelope.SignatureEntry;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;

/**
 * Lecture d'une enveloppe signée : JWS en sérialisation JSON générale (RFC 7515 §7.2.1).
 *
 * <p>Les contrôles suivent l'ordre fixé par docs/PROTOCOL.md, pour que chaque enveloppe refusée
 * le soit avec le même code dans les trois langages.
 */
public final class EnvelopeCodec {

    /** Taille maximale d'une enveloppe, en octets. */
    public static final int MAX_ENVELOPE_BYTES = 1_048_576;

    /** Nombre maximal de signatures dans une enveloppe. */
    public static final int MAX_SIGNATURES = 4;

    /** Algorithmes de signature admis. */
    public static final Set<String> SUPPORTED_ALGS = Set.of("ES256");

    private static final Pattern TYP = Pattern.compile("custody\\.[a-z][a-z0-9-]{0,39}");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{22}");
    private static final Pattern SIGNER = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final Pattern KID = Pattern.compile("[0-9a-f]{64}");

    private static final Set<String> ENVELOPE_MEMBERS = Set.of("payload", "signatures");
    private static final Set<String> SIGNATURE_MEMBERS = Set.of("protected", "signature");
    private static final Set<String> HEADER_MEMBERS = Set.of("alg", "kid", "typ");

    private EnvelopeCodec() {
    }

    /**
     * Lit une enveloppe et contrôle sa forme.
     *
     * @param data octets de l'enveloppe
     * @return l'enveloppe, dont les signatures restent à vérifier
     * @throws ProtocolException avec le code du premier contrôle qui échoue
     */
    public static Envelope parse(byte[] data) throws ProtocolException {
        if (data.length > MAX_ENVELOPE_BYTES) {
            throw new ProtocolException(ErrorCode.ENV_TOO_LARGE);
        }

        // 1. Forme de l'enveloppe
        JsonObject env;
        try {
            env = StrictJson.parseObject(data);
        } catch (StrictJsonException e) {
            throw new ProtocolException(ErrorCode.ENV_MALFORMED, e.getMessage(), e);
        }
        if (!env.members().keySet().equals(ENVELOPE_MEMBERS)
                || !(env.members().get("payload") instanceof JsonString(String payloadB64))
                || !(env.members().get("signatures") instanceof JsonArray(List<JsonValue> entries))
                || entries.isEmpty()
                || entries.size() > MAX_SIGNATURES) {
            throw new ProtocolException(ErrorCode.ENV_MALFORMED, "membres de l'enveloppe");
        }
        List<String[]> rawEntries = new ArrayList<>();
        for (JsonValue entry : entries) {
            if (!(entry instanceof JsonObject object)
                    || !object.members().keySet().equals(SIGNATURE_MEMBERS)
                    || object.string("protected") == null
                    || object.string("signature") == null) {
                throw new ProtocolException(ErrorCode.ENV_MALFORMED, "entrée de signature");
            }
            rawEntries.add(new String[] {object.string("protected"), object.string("signature")});
        }

        // 2. Base64url
        byte[] payloadBytes = decode(payloadB64);
        List<byte[][]> decoded = new ArrayList<>();
        for (String[] raw : rawEntries) {
            decoded.add(new byte[][] {decode(raw[0]), decode(raw[1])});
        }

        // 3. Contenu
        JsonObject payload;
        try {
            payload = StrictJson.parseObject(payloadBytes);
        } catch (StrictJsonException e) {
            throw new ProtocolException(ErrorCode.ENV_PAYLOAD_JSON, e.getMessage(), e);
        }
        String typ = payload.string("typ");
        Long version = payload.integer("v");
        String id = payload.string("id");
        String signer = payload.string("signer");
        Long iat = payload.integer("iat");
        if (typ == null || !TYP.matcher(typ).matches()
                || version == null || version != 1
                || id == null || !ID.matcher(id).matches() || !isCanonicalBase64(id)
                || signer == null || !SIGNER.matcher(signer).matches()
                || iat == null || iat < 0) {
            throw new ProtocolException(ErrorCode.ENV_PAYLOAD_FIELDS);
        }

        // 4. En-têtes protégés
        List<SignatureEntry> signatures = new ArrayList<>();
        for (int i = 0; i < rawEntries.size(); i++) {
            JsonObject header;
            try {
                header = StrictJson.parseObject(decoded.get(i)[0]);
            } catch (StrictJsonException e) {
                throw new ProtocolException(ErrorCode.ENV_HEADER, e.getMessage(), e);
            }
            String alg = header.string("alg");
            String kid = header.string("kid");
            String headerTyp = header.string("typ");
            if (!header.members().keySet().equals(HEADER_MEMBERS)
                    || alg == null || kid == null || headerTyp == null
                    || !KID.matcher(kid).matches()) {
                throw new ProtocolException(ErrorCode.ENV_HEADER);
            }
            if (!SUPPORTED_ALGS.contains(alg)) {
                throw new ProtocolException(ErrorCode.ENV_ALG, alg);
            }
            if (!headerTyp.equals(typ)) {
                throw new ProtocolException(ErrorCode.ENV_TYPE_MISMATCH);
            }
            signatures.add(new SignatureEntry(alg, kid, rawEntries.get(i)[0], decoded.get(i)[1]));
        }

        // 5. Une clé ne signe qu'une fois
        Set<String> kids = new HashSet<>();
        for (SignatureEntry signature : signatures) {
            if (!kids.add(signature.kid())) {
                throw new ProtocolException(ErrorCode.ENV_SIG_DUPLICATE);
            }
        }

        return new Envelope(payloadB64, payloadBytes, payload, signatures);
    }

    private static byte[] decode(String text) throws ProtocolException {
        try {
            return Base64Url.decode(text);
        } catch (IllegalArgumentException e) {
            throw new ProtocolException(ErrorCode.ENV_BASE64, e.getMessage(), e);
        }
    }

    private static boolean isCanonicalBase64(String text) {
        try {
            Base64Url.decode(text);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
