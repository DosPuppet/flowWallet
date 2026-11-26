package io.flowwallet.custody.protocol;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;

import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;

/**
 * Outil en ligne de commande des preuves croisées du lot 0 (lancé par {@code tools/proof/java_tool.py}).
 *
 * <p>Il vit dans les sources de test : les serveurs ne signent jamais d'objet du protocole, et la
 * signature ci-dessous n'existe que pour prouver qu'un objet signé par le JDK est accepté par
 * Python et par le navigateur.
 *
 * <pre>
 * verify &lt;enveloppe&gt; &lt;clés.json&gt; [type attendu]   affiche OK ou le code de refus
 * sign &lt;contenu&gt; &lt;pkcs8 en base64url&gt; &lt;pub en base64url&gt; &lt;sortie&gt;
 * </pre>
 */
public final class ProofTool {

    private ProofTool() {
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "verify" -> {
                byte[] envelope = Files.readAllBytes(Path.of(args[1]));
                JsonObject keys = StrictJson.parseObject(Files.readAllBytes(Path.of(args[2])));
                String expectedTyp = args.length > 3 ? args[3] : null;
                System.out.println(outcome(
                        envelope, keys(keys.members().get("keys")), expectedTyp));
            }
            case "sign" -> Files.write(Path.of(args[4]), sign(Files.readAllBytes(Path.of(args[1])), args[2], args[3]));
            default -> throw new IllegalArgumentException("commande inconnue : " + args[0]);
        }
    }

    /** Résultat d'une vérification : {@code OK} ou le nom du code de refus. */
    static String outcome(byte[] envelope, List<KeyEntry> keys, String expectedTyp) {
        try {
            EnvelopeVerifier.open(envelope, keys, expectedTyp);
            return "OK";
        } catch (ProtocolException e) {
            return e.code().name();
        }
    }

    static List<KeyEntry> keys(JsonValue list) {
        List<KeyEntry> keys = new ArrayList<>();
        for (JsonValue item : ((JsonArray) list).items()) {
            JsonObject key = (JsonObject) item;
            keys.add(new KeyEntry(key.string("alg"), key.string("pub")));
        }
        return keys;
    }

    /** Signe les octets exacts d'un contenu et rend le texte de l'enveloppe. */
    static byte[] sign(byte[] payload, String pkcs8B64, String pubB64) throws Exception {
        PrivateKey key = KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64Url.decode(pkcs8B64)));
        String typ = StrictJson.parseObject(payload).string("typ");
        String header = "{\"alg\":\"ES256\",\"kid\":\"" + new KeyEntry("ES256", pubB64).kid()
                + "\",\"typ\":\"" + typ + "\"}";
        String protectedB64 = Base64Url.encode(header.getBytes(StandardCharsets.UTF_8));
        String payloadB64 = Base64Url.encode(payload);

        Signature signer = Signature.getInstance(Es256.JDK_ALGORITHM);
        signer.initSign(key);
        signer.update((protectedB64 + "." + payloadB64).getBytes(StandardCharsets.US_ASCII));
        String signatureB64 = Base64Url.encode(signer.sign());

        String envelope = "{\"payload\":\"" + payloadB64 + "\",\"signatures\":[{\"protected\":\""
                + protectedB64 + "\",\"signature\":\"" + signatureB64 + "\"}]}";
        return envelope.getBytes(StandardCharsets.UTF_8);
    }
}
