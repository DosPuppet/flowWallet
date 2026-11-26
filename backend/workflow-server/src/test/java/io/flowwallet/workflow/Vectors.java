package io.flowwallet.workflow;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.flowwallet.custody.protocol.JsonValue;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.custody.protocol.StrictJsonException;

/** Lecture des vecteurs de {@code protocol/vectors/} pour les tests du serveur de workflows. */
final class Vectors {

    private Vectors() {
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

    static JsonObject object(JsonObject parent, String name) {
        return (JsonObject) parent.members().get(name);
    }

    static List<JsonObject> objects(JsonObject parent, String name) {
        return ((JsonArray) parent.members().get(name)).items().stream().map(value -> (JsonObject) value).toList();
    }

    /** Liste de chaînes (des enveloppes en base64url, le plus souvent). */
    static List<String> strings(JsonObject parent, String name) {
        List<String> result = new ArrayList<>();
        for (JsonValue item : ((JsonArray) parent.members().get(name)).items()) {
            result.add(((JsonString) item).value());
        }
        return result;
    }

    /** Écrit une liste de chaînes en tableau JSON. */
    static String jsonArray(List<String> items) {
        return items.isEmpty() ? "[]" : "[\"" + String.join("\",\"", items) + "\"]";
    }
}
