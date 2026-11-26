package io.flowwallet.custody.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.ProtocolException;

/**
 * Chaîne de configuration : une règle, un vecteur (au moins), un code de refus.
 *
 * <p>Les vecteurs de {@code protocol/vectors/config-chains.json} sont construits par l'outillage
 * Python, indépendant de ce code.
 */
class ConfigChainVectorsTest {

    private static final JsonObject VECTORS = RuleVectors.load("config-chains.json");

    private static String outcome(JsonObject testCase) {
        try {
            RuleVectors.chain(testCase);
            return "OK";
        } catch (ProtocolException e) {
            return e.code().name();
        }
    }

    @TestFactory
    Stream<DynamicTest> sharedVectors() {
        return RuleVectors.cases(VECTORS).stream().map(testCase -> dynamicTest(testCase.string("name"), () ->
                assertThat(outcome(testCase)).as(testCase.string("description")).isEqualTo(testCase.string("expect"))));
    }

    private static JsonObject named(String name) {
        return RuleVectors.cases(VECTORS).stream().filter(c -> name.equals(c.string("name"))).findFirst().orElseThrow();
    }

    @Test
    void chainKeepsEveryVersionAndFindsThemByHash() throws Exception {
        ConfigChain chain = RuleVectors.chain(named("ok-three-versions"));

        assertThat(chain.versions()).hasSize(3);
        assertThat(chain.head().seq()).isEqualTo(2);
        assertThat(chain.head().signer()).isEqualTo("albert");
        assertThat(chain.find(chain.versions().get(1).hash())).contains(chain.versions().get(1));
        assertThat(chain.find("0".repeat(64))).isEmpty();
        assertThat(chain.versions().get(1).prev()).isEqualTo(chain.versions().get(0).hash());
    }

    @Test
    void refusedVersionLeavesTheChainUntouched() throws Exception {
        JsonObject refused = named("quorum-one-approval");
        JsonObject firstStep = (JsonObject) ((io.flowwallet.custody.protocol.JsonValue.JsonArray) refused.members().get("steps")).items().get(0);
        JsonObject secondStep = (JsonObject) ((io.flowwallet.custody.protocol.JsonValue.JsonArray) refused.members().get("steps")).items().get(1);
        ConfigChain chain = ConfigChain.start(refused.string("anchor"), RuleVectors.envelope(firstStep, "config"));

        try {
            chain.append(RuleVectors.envelope(secondStep, "config"), RuleVectors.envelopes(secondStep, "approvals"));
        } catch (ProtocolException expected) {
            // attendu : quorum non atteint
        }

        assertThat(chain.versions()).hasSize(1);
        assertThat(chain.head().seq()).isZero();
    }
}
