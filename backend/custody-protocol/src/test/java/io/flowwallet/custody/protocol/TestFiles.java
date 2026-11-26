package io.flowwallet.custody.protocol;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;

/** Accès aux vecteurs de test de {@code protocol/vectors/}, à la racine du dépôt. */
final class TestFiles {

    private TestFiles() {
    }

    /** Racine du dépôt : premier dossier parent qui contient {@code protocol/vectors}. */
    static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("protocol").resolve("vectors"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("protocol/vectors introuvable au-dessus de " + Path.of("").toAbsolutePath());
    }

    /** Les cas d'un fichier de vecteurs. */
    static List<JsonValue> cases(String fileName) {
        try {
            byte[] bytes = Files.readAllBytes(repoRoot().resolve("protocol/vectors").resolve(fileName));
            JsonObject document = StrictJson.parseObject(bytes);
            return ((JsonArray) document.members().get("cases")).items();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (StrictJsonException e) {
            throw new IllegalStateException(fileName + " n'est pas du JSON strict", e);
        }
    }
}
