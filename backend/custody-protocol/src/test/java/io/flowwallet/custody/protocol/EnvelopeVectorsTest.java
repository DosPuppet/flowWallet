package io.flowwallet.custody.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import io.flowwallet.custody.protocol.JsonValue.JsonObject;

/**
 * Preuve du lot 0, côté Java : les enveloppes signées par Python, par Java et dans Chromium sont
 * vérifiées par le JDK, et chaque enveloppe refusée l'est avec le code attendu.
 */
class EnvelopeVectorsTest {

    @TestFactory
    Stream<DynamicTest> sharedVectors() {
        return TestFiles.cases("envelopes.json").stream().map(value -> {
            JsonObject testCase = (JsonObject) value;
            String name = testCase.string("producer") + " / " + testCase.string("name");
            return dynamicTest(name, () -> {
                byte[] envelope = Base64Url.decode(testCase.string("envelope"));

                String actual = ProofTool.outcome(
                        envelope, ProofTool.keys(testCase.members().get("keys")), testCase.string("expectedTyp"));

                assertThat(actual).as(testCase.string("description")).isEqualTo(testCase.string("expect"));
                if (testCase.string("contentHash") != null) {
                    assertThat(EnvelopeCodec.parse(envelope).contentHash()).isEqualTo(testCase.string("contentHash"));
                }
            });
        });
    }

    @Test
    void vectorsCoverTheThreeProducers() {
        List<String> producers = TestFiles.cases("envelopes.json").stream()
                .map(value -> (JsonObject) value)
                .filter(testCase -> "OK".equals(testCase.string("expect")))
                .map(testCase -> testCase.string("producer"))
                .distinct()
                .toList();

        assertThat(producers).contains("python", "java", "chromium");
    }

    @Test
    void oversizedEnvelopeIsRefusedBeforeParsing() {
        byte[] tooLarge = new byte[EnvelopeCodec.MAX_ENVELOPE_BYTES + 1];

        assertThat(ProofTool.outcome(tooLarge, List.of(), null)).isEqualTo("ENV_TOO_LARGE");
    }
}
