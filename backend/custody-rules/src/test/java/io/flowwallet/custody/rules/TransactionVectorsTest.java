package io.flowwallet.custody.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ObjectReader;
import io.flowwallet.custody.protocol.objects.Validation;
import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.custody.rules.TransactionRules.IntentContext;
import io.flowwallet.custody.rules.TransactionRules.Progress;
import io.flowwallet.custody.rules.TransactionRules.VerifiedDossier;

/**
 * Règles d'une transaction : une règle, un vecteur (au moins), un code de refus.
 *
 * <p>Les vecteurs de {@code protocol/vectors/transactions.json} sont construits par l'outillage
 * Python, indépendant de ce code. Chaque cas dit ce qu'il présente aux règles ({@code kind}).
 */
class TransactionVectorsTest {

    private static final JsonObject VECTORS = RuleVectors.load("transactions.json");
    private static final Map<String, ConfigChain> CHAINS = new HashMap<>();

    /** Chaîne nommée du fichier de vecteurs ; toutes doivent être valables. */
    private static ConfigChain chain(String name) throws ProtocolException {
        ConfigChain chain = CHAINS.get(name);
        if (chain == null) {
            chain = RuleVectors.chain((JsonObject) ((JsonObject) VECTORS.members().get("chains")).members().get(name));
            CHAINS.put(name, chain);
        }
        return chain;
    }

    /** Validations déjà admises par le passé : elles sont relues, pas rejugées. */
    private static List<Validation> accepted(JsonObject testCase) throws ProtocolException {
        List<Validation> validations = new ArrayList<>();
        for (byte[] envelope : RuleVectors.envelopes(testCase, "accepted")) {
            validations.add(ObjectReader.read(EnvelopeCodec.parse(envelope), Validation.class));
        }
        return validations;
    }

    private static String run(JsonObject testCase) throws ProtocolException {
        ConfigChain chain = chain(testCase.string("chain"));
        long now = testCase.integer("now");
        byte[] intent = RuleVectors.envelope(testCase, "intent");
        switch (testCase.string("kind")) {
            case "intent" -> TransactionRules.admitIntent(chain, intent, now);
            case "dossier" -> TransactionRules.verifyDossier(
                    chain,
                    new Dossier(intent, RuleVectors.envelopes(testCase, "validations"), RuleVectors.envelope(testCase, "sendOrder")),
                    now);
            case "validation" -> TransactionRules.admitValidation(
                    TransactionRules.openIntent(chain, intent), accepted(testCase), RuleVectors.envelope(testCase, "candidate"), now);
            case "cancellation" -> TransactionRules.admitCancellation(
                    TransactionRules.openIntent(chain, intent), RuleVectors.envelope(testCase, "candidate"));
            case "progress" -> {
                Progress progress = TransactionRules.progress(TransactionRules.openIntent(chain, intent), accepted(testCase), now);
                JsonObject expected = (JsonObject) testCase.members().get("expectState");
                assertThat(progress.state().name()).isEqualTo(expected.string("state"));
                assertThat((long) progress.step()).isEqualTo(expected.integer("step"));
            }
            default -> throw new IllegalArgumentException("sorte de cas inconnue : " + testCase.string("kind"));
        }
        return "OK";
    }

    private static String outcome(JsonObject testCase) {
        try {
            return run(testCase);
        } catch (ProtocolException e) {
            return e.code().name();
        }
    }

    @TestFactory
    Stream<DynamicTest> sharedVectors() {
        return RuleVectors.cases(VECTORS).stream().map(testCase -> dynamicTest(
                testCase.string("kind") + " / " + testCase.string("name"),
                () -> assertThat(outcome(testCase)).as(testCase.string("description")).isEqualTo(testCase.string("expect"))));
    }

    private static JsonObject named(String name) {
        return RuleVectors.cases(VECTORS).stream().filter(c -> name.equals(c.string("name"))).findFirst().orElseThrow();
    }

    @Test
    void verifiedDossierGivesTheGatewayWhatItNeedsToBuildTheTransaction() throws Exception {
        JsonObject nominal = named("ok-nominal");

        VerifiedDossier verified = TransactionRules.verifyDossier(
                chain("base"),
                new Dossier(
                        RuleVectors.envelope(nominal, "intent"),
                        RuleVectors.envelopes(nominal, "validations"),
                        RuleVectors.envelope(nominal, "sendOrder")),
                nominal.integer("now"));

        IntentContext context = verified.context();
        assertThat(context.creator().id()).isEqualTo("bruno");
        assertThat(context.intent().params().amountWei()).isEqualTo(new BigInteger("250000000000000000"));
        assertThat(context.intent().params().to()).isEqualTo("0x70997970c51812dc3a010c7d01b50e0d17dc79c8");
        assertThat(verified.currentAccount().address()).isEqualTo("0x00000000000000000000000000000000000f10a7");
        assertThat(verified.currentAccount().keyRef()).isEqualTo("hsm-key-1");
        assertThat(verified.currentNetwork().chainId()).isEqualTo(31337);
        assertThat(verified.validations()).hasSize(2);
        assertThat(verified.validations().get(0)).extracting(Validation::signer).containsExactly("chloe");
        assertThat(verified.validations().get(1)).extracting(Validation::signer).containsExactlyInAnyOrder("david", "emma");
        assertThat(verified.sendOrder().signer()).isEqualTo("fanny");
    }

    @Test
    void feeCapsComeFromTheCurrentVersion() throws Exception {
        JsonObject cosmetic = named("changed-cosmetic");

        VerifiedDossier verified = TransactionRules.verifyDossier(
                chain("cosmetic"),
                new Dossier(
                        RuleVectors.envelope(cosmetic, "intent"),
                        RuleVectors.envelopes(cosmetic, "validations"),
                        RuleVectors.envelope(cosmetic, "sendOrder")),
                cosmetic.integer("now"));

        // La version citée plafonne à 100 gwei ; la version courante à 50 : c'est elle qui s'applique.
        assertThat(verified.context().network().maxFeePerGasWei()).isEqualTo(new BigInteger("100000000000"));
        assertThat(verified.currentNetwork().maxFeePerGasWei()).isEqualTo(new BigInteger("50000000000"));
    }
}
