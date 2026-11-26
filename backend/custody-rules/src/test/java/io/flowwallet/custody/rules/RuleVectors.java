package io.flowwallet.custody.rules;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.JsonValue;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.custody.protocol.StrictJsonException;

/** Lecture des vecteurs de règles de {@code protocol/vectors/}, construits par l'outillage Python. */
final class RuleVectors {

    private RuleVectors() {
    }

    static JsonObject load(String fileName) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("protocol/vectors"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("protocol/vectors introuvable");
        }
        try {
            return StrictJson.parseObject(Files.readAllBytes(dir.resolve("protocol/vectors").resolve(fileName)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (StrictJsonException e) {
            throw new IllegalStateException(fileName + " n'est pas du JSON strict", e);
        }
    }

    static List<JsonObject> cases(JsonObject document) {
        return ((JsonArray) document.members().get("cases")).items().stream().map(value -> (JsonObject) value).toList();
    }

    /** Une enveloppe d'un fichier de vecteurs (texte en base64url). */
    static byte[] envelope(JsonObject object, String name) {
        return Base64Url.decode(object.string(name));
    }

    static List<byte[]> envelopes(JsonObject object, String name) {
        List<byte[]> result = new ArrayList<>();
        for (JsonValue item : ((JsonArray) object.members().get(name)).items()) {
            result.add(Base64Url.decode(((JsonString) item).value()));
        }
        return result;
    }

    /** Construit une chaîne à partir de son ancre et de ses versions, dans l'ordre. */
    static ConfigChain chain(JsonObject description) throws ProtocolException {
        List<JsonValue> steps = ((JsonArray) description.members().get("steps")).items();
        ConfigChain chain = ConfigChain.start(description.string("anchor"), envelope((JsonObject) steps.getFirst(), "config"));
        for (JsonValue step : steps.subList(1, steps.size())) {
            chain = chain.append(envelope((JsonObject) step, "config"), envelopes((JsonObject) step, "approvals"));
        }
        return chain;
    }
}
