package io.flowwallet.chain.evm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.StrictJson;

/**
 * Preuve du lot 0 : une transaction EIP-1559 construite avec web3j et assemblée avec une signature
 * produite ailleurs est, à l'octet près, celle que produit eth-account (Python) pour la même clé.
 *
 * <p>Les vecteurs sont dans {@code protocol/vectors/eip1559.json}.
 */
class Eip1559VectorsTest {

    private static final HexFormat HEX = HexFormat.of();

    private static final JsonObject VECTORS = load();

    private static JsonObject load() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("protocol/vectors"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("protocol/vectors introuvable");
        }
        try {
            return StrictJson.parseObject(Files.readAllBytes(dir.resolve("protocol/vectors/eip1559.json")));
        } catch (Exception e) {
            throw new IllegalStateException("eip1559.json illisible", e);
        }
    }

    private static UnsignedTransaction transaction(JsonObject testCase) {
        return UnsignedTransaction.of(new Eip1559Transfer(
                testCase.integer("chainId"),
                new BigInteger(testCase.string("nonce")),
                new BigInteger(testCase.string("maxPriorityFeePerGas")),
                new BigInteger(testCase.string("maxFeePerGas")),
                new BigInteger(testCase.string("gasLimit")),
                testCase.string("to"),
                new BigInteger(testCase.string("valueWei"))));
    }

    private static Stream<JsonObject> cases() {
        return ((JsonArray) VECTORS.members().get("cases")).items().stream().map(value -> (JsonObject) value);
    }

    @TestFactory
    Stream<DynamicTest> digestMatchesEthAccount() {
        return cases().map(testCase -> dynamicTest(testCase.string("name"), () ->
                assertThat(HEX.formatHex(transaction(testCase).digest())).isEqualTo(testCase.string("digest"))));
    }

    @TestFactory
    Stream<DynamicTest> assembledTransactionMatchesEthAccount() {
        String address = VECTORS.string("address");
        return cases().map(testCase -> dynamicTest(testCase.string("name"), () -> {
            byte[] signature = HEX.parseHex(testCase.string("signature"));

            SignedTransaction signed = SignatureAssembler.assemble(transaction(testCase), signature, address);

            assertThat(HEX.formatHex(signed.encoded())).isEqualTo(testCase.string("rawTransaction"));
            assertThat(signed.hash()).isEqualTo("0x" + testCase.string("hash"));
            assertThat((long) signed.yParity()).isEqualTo(testCase.integer("yParity"));
        }));
    }

    @TestFactory
    Stream<DynamicTest> highSSignatureGivesTheSameTransaction() {
        String address = VECTORS.string("address");
        return cases().map(testCase -> dynamicTest(testCase.string("name"), () -> {
            byte[] highS = HEX.parseHex(testCase.string("signatureHighS"));

            SignedTransaction signed = SignatureAssembler.assemble(transaction(testCase), highS, address);

            assertThat(HEX.formatHex(signed.encoded())).isEqualTo(testCase.string("rawTransaction"));
        }));
    }

    @Test
    void addressIsDerivedFromThePublicKey() {
        byte[] publicKey = HEX.parseHex(VECTORS.string("publicKey"));

        assertThat(SignatureAssembler.addressOf(publicKey)).isEqualTo(VECTORS.string("address"));
    }

    @Test
    void signatureOfAnotherAccountIsRefused() {
        JsonObject testCase = cases().findFirst().orElseThrow();
        byte[] signature = HEX.parseHex(testCase.string("signature"));

        assertThatThrownBy(() -> SignatureAssembler.assemble(
                transaction(testCase), signature, "0x70997970c51812dc3a010c7d01b50e0d17dc79c8"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("n'est pas celle du compte");
    }

    @Test
    void signatureOfAnotherTransactionIsRefused() {
        JsonObject first = cases().findFirst().orElseThrow();
        JsonObject second = cases().skip(1).findFirst().orElseThrow();
        byte[] signatureOfFirst = HEX.parseHex(first.string("signature"));

        assertThatThrownBy(() -> SignatureAssembler.assemble(
                transaction(second), signatureOfFirst, VECTORS.string("address")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformedSignaturesAreRefused() {
        UnsignedTransaction transaction = transaction(cases().findFirst().orElseThrow());
        String address = VECTORS.string("address");
        byte[] orderAsS = new byte[64];
        orderAsS[31] = 1;
        System.arraycopy(SignatureAssembler.N.toByteArray(), 1, orderAsS, 32, 32);

        assertThatThrownBy(() -> SignatureAssembler.assemble(transaction, new byte[63], address))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignatureAssembler.assemble(transaction, new byte[64], address))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignatureAssembler.assemble(transaction, orderAsS, address))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
