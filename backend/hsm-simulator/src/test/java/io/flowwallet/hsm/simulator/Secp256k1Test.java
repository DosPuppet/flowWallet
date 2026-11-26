package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/** Signature secp256k1 du HSM simulé, comparée à une référence indépendante (eth-account). */
class Secp256k1Test {

    private static final HexFormat HEX = HexFormat.of();

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ethAccountVectors() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(dir.resolve("protocol/vectors"))) {
            dir = dir.getParent();
        }
        return JsonMapper.builder().build().readValue(Files.readAllBytes(dir.resolve("protocol/vectors/eip1559.json")), Map.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void signatureIsTheOneEthAccountProducesUpToTheFormOfS() throws Exception {
        Map<String, Object> vectors = ethAccountVectors();
        byte[] privateKey = HEX.parseHex((String) vectors.get("privateKey"));

        for (Map<String, Object> testCase : (List<Map<String, Object>>) vectors.get("cases")) {
            String signature = HEX.formatHex(Secp256k1.sign(privateKey, HEX.parseHex((String) testCase.get("digest"))));

            // eth-account rend toujours la forme basse de s ; le HSM rend l'une ou l'autre.
            assertThat(signature).as((String) testCase.get("name")).isIn(testCase.get("signature"), testCase.get("signatureHighS"));
        }
    }

    @Test
    void publicKeyIsTheOneEthAccountDerives() throws Exception {
        Map<String, Object> vectors = ethAccountVectors();

        byte[] publicKey = Secp256k1.publicKey(HEX.parseHex((String) vectors.get("privateKey")));

        assertThat(HEX.formatHex(publicKey)).isEqualTo(vectors.get("publicKey"));
    }

    @Test
    void generatedKeySignsWhatItsPublicKeyVerifies() {
        SecureRandom random = new SecureRandom();
        byte[] privateKey = Secp256k1.generatePrivateKey(random);
        byte[] publicKey = Secp256k1.publicKey(privateKey);
        byte[] digest = new byte[32];
        random.nextBytes(digest);
        byte[] otherDigest = digest.clone();
        otherDigest[0] ^= 1;

        byte[] signature = Secp256k1.sign(privateKey, digest);

        assertThat(privateKey).hasSize(32);
        assertThat(publicKey).hasSize(65).startsWith(0x04);
        assertThat(signature).hasSize(64);
        assertThat(Secp256k1.verify(publicKey, digest, signature)).isTrue();
        assertThat(Secp256k1.verify(publicKey, otherDigest, signature)).isFalse();
        assertThat(Secp256k1.verify(Secp256k1.publicKey(Secp256k1.generatePrivateKey(random)), digest, signature)).isFalse();
    }

    @Test
    void signatureIsDeterministic() {
        byte[] privateKey = Secp256k1.generatePrivateKey(new SecureRandom());
        byte[] digest = new byte[32];

        assertThat(Secp256k1.sign(privateKey, digest)).isEqualTo(Secp256k1.sign(privateKey, digest));
    }

    @Test
    void malformedPrivateKeysAreRefused() {
        assertThatThrownBy(() -> Secp256k1.publicKey(new byte[32])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Secp256k1.publicKey(new byte[31])).isInstanceOf(IllegalArgumentException.class);
        byte[] aboveOrder = new byte[32];
        java.util.Arrays.fill(aboveOrder, (byte) 0xff);
        assertThatThrownBy(() -> Secp256k1.sign(aboveOrder, new byte[32])).isInstanceOf(IllegalArgumentException.class);
    }
}
