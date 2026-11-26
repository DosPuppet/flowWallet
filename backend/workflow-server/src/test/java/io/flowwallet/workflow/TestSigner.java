package io.flowwallet.workflow;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.Es256;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.KeyEntry;

/**
 * Signe des objets au nom des personnages de test, avec les clés de {@code keys.json}.
 *
 * <p>N'existe que dans les tests : les serveurs ne signent jamais d'objet du protocole. Sert ici à
 * répondre aux défis de connexion, qui sont tirés au hasard et ne peuvent donc pas venir des
 * vecteurs.
 */
final class TestSigner {

    private static final JsonObject PERSONAS = Vectors.object(Vectors.load("keys.json"), "personas");
    private static final SecureRandom RANDOM = new SecureRandom();

    private TestSigner() {
    }

    /** Réponse de connexion signée, en base64url de l'enveloppe. */
    static String login(String who, String aud, String challenge, long now) throws Exception {
        byte[] id = new byte[16];
        RANDOM.nextBytes(id);
        String content = "{\"typ\":\"custody.login\",\"v\":1,\"id\":\"" + Base64Url.encode(id) + "\",\"signer\":\"" + who
                + "\",\"iat\":" + now + ",\"aud\":\"" + aud + "\",\"challenge\":\"" + challenge + "\",\"exp\":" + (now + 60) + "}";
        return Base64Url.encode(sign(who, content, "custody.login").getBytes(StandardCharsets.UTF_8));
    }

    /** Enveloppe d'un contenu, signée par la clé d'un personnage. */
    static String sign(String who, String content, String typ) throws Exception {
        JsonObject persona = Vectors.object(PERSONAS, who);
        String kid = new KeyEntry("ES256", persona.string("pub")).kid();
        String protectedB64 = Base64Url.encode(
                ("{\"alg\":\"ES256\",\"kid\":\"" + kid + "\",\"typ\":\"" + typ + "\"}").getBytes(StandardCharsets.UTF_8));
        String payloadB64 = Base64Url.encode(content.getBytes(StandardCharsets.UTF_8));
        Signature signer = Signature.getInstance(Es256.JDK_ALGORITHM);
        signer.initSign(KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64Url.decode(persona.string("pkcs8")))));
        signer.update((protectedB64 + "." + payloadB64).getBytes(StandardCharsets.US_ASCII));
        return "{\"payload\":\"" + payloadB64 + "\",\"signatures\":[{\"protected\":\"" + protectedB64
                + "\",\"signature\":\"" + Base64Url.encode(signer.sign()) + "\"}]}";
    }
}
