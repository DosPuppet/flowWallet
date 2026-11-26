package io.flowwallet.custody.protocol;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Valeur JSON lue par {@link StrictJson}.
 *
 * <p>Il n'existe pas de nombre flottant : le protocole n'admet que des entiers, et les montants
 * sont des chaînes décimales.
 */
public sealed interface JsonValue {

    /** Objet JSON ; l'ordre des membres est celui du texte lu. */
    record JsonObject(Map<String, JsonValue> members) implements JsonValue {

        public JsonObject {
            members = Collections.unmodifiableMap(members);
        }

        /** Le membre s'il existe et s'il est une chaîne, sinon {@code null}. */
        public String string(String name) {
            return members.get(name) instanceof JsonString(String value) ? value : null;
        }

        /** Le membre s'il existe et s'il est un entier, sinon {@code null}. */
        public Long integer(String name) {
            return members.get(name) instanceof JsonInt(long value) ? value : null;
        }
    }

    /** Tableau JSON. */
    record JsonArray(List<JsonValue> items) implements JsonValue {

        public JsonArray {
            items = Collections.unmodifiableList(items);
        }
    }

    /** Chaîne JSON, après traitement des échappements. */
    record JsonString(String value) implements JsonValue {
    }

    /** Entier JSON, dans l'intervalle sûr ±(2^53 − 1). */
    record JsonInt(long value) implements JsonValue {
    }

    /** Booléen JSON. */
    record JsonBool(boolean value) implements JsonValue {
    }

    /** Le littéral {@code null}. */
    enum JsonNull implements JsonValue {
        INSTANCE
    }
}
