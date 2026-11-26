package io.flowwallet.custody.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Person;
import io.flowwallet.custody.rules.TransactionRules.IntentContext;

/** Critère du lot 1 : chaque code de refus des règles est atteint par au moins un test. */
class RuleCoverageTest {

    /**
     * Codes qu'aucun vecteur ne peut atteindre : pour qu'une clé serve à deux signataires, il
     * faudrait une version de configuration que la chaîne refuse déjà. Le contrôle reste, par
     * prudence, et il est éprouvé directement ci-dessous.
     */
    private static final Set<ErrorCode> NOT_REACHABLE_BY_VECTORS = EnumSet.of(ErrorCode.TX_KEY_REPEATED);

    private static Set<ErrorCode> expectedBy(String fileName) {
        Set<ErrorCode> codes = EnumSet.noneOf(ErrorCode.class);
        for (JsonObject testCase : RuleVectors.cases(RuleVectors.load(fileName))) {
            if (!"OK".equals(testCase.string("expect"))) {
                codes.add(ErrorCode.valueOf(testCase.string("expect")));
            }
        }
        return codes;
    }

    @Test
    void everyRuleCodeHasAVector() {
        Set<ErrorCode> covered = EnumSet.noneOf(ErrorCode.class);
        covered.addAll(expectedBy("objects.json"));
        covered.addAll(expectedBy("config-chains.json"));
        covered.addAll(expectedBy("transactions.json"));

        List<ErrorCode> missing = EnumSet.allOf(ErrorCode.class).stream()
                .filter(code -> !code.name().startsWith("ENV_"))
                .filter(code -> !NOT_REACHABLE_BY_VECTORS.contains(code))
                .filter(code -> !covered.contains(code))
                .toList();

        assertThat(missing).as("codes de refus sans vecteur").isEmpty();
    }

    @Test
    void sameKeyForTwoSignersIsRefused() {
        KeyEntry shared = new KeyEntry("ES256", "clé-partagée");
        Person creator = new Person("bruno", "Bruno", List.of(new KeyEntry("ES256", "clé-de-bruno")));
        Person first = new Person("chloe", "Chloé", List.of(shared));
        Person second = new Person("david", "David", List.of(new KeyEntry("ES256", "clé-de-david"), shared));
        IntentContext context = new IntentContext(null, null, null, creator, null, null, null);

        assertThatThrownBy(() -> TransactionRules.checkDistinct(context, List.of(creator, first, second), false))
                .isInstanceOf(ProtocolException.class)
                .extracting(e -> ((ProtocolException) e).code())
                .isEqualTo(ErrorCode.TX_KEY_REPEATED);
    }
}
