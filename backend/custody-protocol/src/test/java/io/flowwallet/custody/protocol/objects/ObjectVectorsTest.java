package io.flowwallet.custody.protocol.objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.EnvelopeVerifier;
import io.flowwallet.custody.protocol.JsonValue;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.custody.protocol.objects.Validation.Decision;

/**
 * Forme des objets : chaque vecteur de {@code protocol/vectors/objects.json} est une enveloppe
 * correctement signée, que le lecteur d'objets doit accepter ou refuser avec le code attendu.
 */
class ObjectVectorsTest {

    private static List<JsonObject> cases() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(dir.resolve("protocol/vectors"))) {
            dir = dir.getParent();
            if (dir == null) {
                throw new IOException("protocol/vectors introuvable");
            }
        }
        JsonObject document = StrictJson.parseObject(Files.readAllBytes(dir.resolve("protocol/vectors/objects.json")));
        return ((JsonArray) document.members().get("cases")).items().stream().map(value -> (JsonObject) value).toList();
    }

    private static SignedObject read(JsonObject testCase) throws ProtocolException {
        List<KeyEntry> keys = new ArrayList<>();
        for (JsonValue item : ((JsonArray) testCase.members().get("keys")).items()) {
            keys.add(new KeyEntry(((JsonObject) item).string("alg"), ((JsonObject) item).string("pub")));
        }
        // L'enveloppe est valable dans tous les cas : seul le contenu est en cause.
        return ObjectReader.read(EnvelopeVerifier.open(Base64Url.decode(testCase.string("envelope")), keys, null));
    }

    private static String outcome(JsonObject testCase) {
        try {
            read(testCase);
            return "OK";
        } catch (ProtocolException e) {
            return e.code().name();
        }
    }

    @TestFactory
    Stream<DynamicTest> sharedVectors() throws Exception {
        return cases().stream().map(testCase -> dynamicTest(testCase.string("name"), () ->
                assertThat(outcome(testCase)).as(testCase.string("description")).isEqualTo(testCase.string("expect"))));
    }

    private static SignedObject valid(String name) throws Exception {
        return read(cases().stream().filter(c -> name.equals(c.string("name"))).findFirst().orElseThrow());
    }

    @Test
    void intentFieldsAreRead() throws Exception {
        Intent intent = (Intent) valid("valid-intent");

        assertThat(intent.signer()).isEqualTo("bruno");
        assertThat(intent.account()).isEqualTo("acc-main");
        assertThat(intent.kind()).isEqualTo("eth.transfer");
        assertThat(intent.params().network()).isEqualTo("local");
        assertThat(intent.params().to()).isEqualTo("0x70997970c51812dc3a010c7d01b50e0d17dc79c8");
        assertThat(intent.params().amountWei()).isEqualTo("250000000000000000");
        assertThat(intent.exp() - intent.header().iat()).isEqualTo(3600);
        assertThat(intent.hash()).hasSize(64);
    }

    @Test
    void configFieldsAreRead() throws Exception {
        ConfigVersion config = (ConfigVersion) valid("valid-config");

        assertThat(config.seq()).isEqualTo(1);
        assertThat(config.adminQuorum()).isEqualTo(2);
        assertThat(config.admins()).extracting(ConfigVersion.Person::id).containsExactly("alice", "albert", "anna");
        assertThat(config.user("chloe")).isPresent();
        assertThat(config.user("alice")).isEmpty();
        assertThat(config.group("grp-c").orElseThrow().members()).containsExactly("david", "emma", "eric", "clara");
        assertThat(config.network("local").orElseThrow().chainId()).isEqualTo(31337);
        assertThat(config.account("acc-frozen").orElseThrow().active()).isFalse();
        ConfigVersion.Workflow workflow = config.workflow("acc-main", "eth.transfer").orElseThrow();
        assertThat(workflow.steps()).containsExactly(new ConfigVersion.Step("grp-b", 1), new ConfigVersion.Step("grp-c", 2));
        assertThat(config.workflow("acc-idle", "eth.transfer")).isEmpty();
    }

    @Test
    void validationFieldsAreRead() throws Exception {
        Validation validation = (Validation) valid("valid-validation");

        assertThat(validation.step()).isEqualTo(2);
        assertThat(validation.decision()).isEqualTo(Decision.APPROVE);
        assertThat(validation.prev()).hasSize(2).isSorted();
        assertThat(validation.comment()).isNull();
    }
}
