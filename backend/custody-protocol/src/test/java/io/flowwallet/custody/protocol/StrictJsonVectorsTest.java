package io.flowwallet.custody.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import io.flowwallet.custody.protocol.JsonValue.JsonBool;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;

/** L'analyseur Java accepte et refuse les mêmes entrées que ceux de TypeScript et de Python. */
class StrictJsonVectorsTest {

    @TestFactory
    Stream<DynamicTest> sharedVectors() {
        return TestFiles.cases("strict-json.json").stream().map(value -> {
            JsonObject testCase = (JsonObject) value;
            byte[] input = Base64Url.decode(testCase.string("input"));
            boolean accept = ((JsonBool) testCase.members().get("accept")).value();
            return dynamicTest(testCase.string("name"), () -> {
                if (accept) {
                    JsonValue parsed = StrictJson.parse(input);
                    if (testCase.members().containsKey("expect")) {
                        assertThat(parsed).isEqualTo(testCase.members().get("expect"));
                    }
                } else {
                    assertThatThrownBy(() -> StrictJson.parse(input)).isInstanceOf(StrictJsonException.class);
                }
            });
        });
    }
}
