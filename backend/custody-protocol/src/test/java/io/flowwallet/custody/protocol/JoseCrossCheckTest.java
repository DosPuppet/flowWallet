package io.flowwallet.custody.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.interfaces.ECPublicKey;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JWSObjectJSON;
import com.nimbusds.jose.crypto.ECDSAVerifier;

import io.flowwallet.custody.protocol.JsonValue.JsonObject;

/**
 * Contre-vérification par une bibliothèque JOSE du commerce (Nimbus) : l'enveloppe est bien un JWS
 * standard en sérialisation JSON générale, et la vérification faite avec le seul JDK dit la même
 * chose qu'elle.
 *
 * <p>Nimbus n'est présent qu'ici ; le code de production ne l'utilise pas.
 */
class JoseCrossCheckTest {

    private static boolean nimbusAccepts(JsonObject testCase) throws Exception {
        String envelope = new String(Base64Url.decode(testCase.string("envelope")), StandardCharsets.UTF_8);
        List<KeyEntry> keys = ProofTool.keys(testCase.members().get("keys"));
        JWSObjectJSON jws = JWSObjectJSON.parse(envelope);
        for (JWSObjectJSON.Signature signature : jws.getSignatures()) {
            String kid = signature.getHeader().getKeyID();
            KeyEntry key = keys.stream().filter(k -> k.kid().equals(kid)).findFirst().orElseThrow();
            ECPublicKey publicKey = (ECPublicKey) Es256.publicKey(Base64Url.decode(key.pub()));
            if (!signature.verify(new ECDSAVerifier(publicKey))) {
                return false;
            }
        }
        return true;
    }

    private static List<JsonObject> cases() {
        return TestFiles.cases("envelopes.json").stream().map(value -> (JsonObject) value).toList();
    }

    @Test
    void nimbusVerifiesEveryValidVector() throws Exception {
        List<JsonObject> valid = cases().stream().filter(c -> "OK".equals(c.string("expect"))).toList();

        assertThat(valid).isNotEmpty();
        for (JsonObject testCase : valid) {
            assertThat(nimbusAccepts(testCase)).as(testCase.string("name")).isTrue();
        }
    }

    @Test
    void nimbusRefusesTheModifiedPayload() throws Exception {
        JsonObject modified = cases().stream()
                .filter(c -> "sig-payload-modified".equals(c.string("name")))
                .findFirst()
                .orElseThrow();

        assertThat(nimbusAccepts(modified)).isFalse();
    }
}
