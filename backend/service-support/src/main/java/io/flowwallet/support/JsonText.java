package io.flowwallet.support;

import java.util.Map;

import io.flowwallet.custody.protocol.JsonValue;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonBool;
import io.flowwallet.custody.protocol.JsonValue.JsonInt;
import io.flowwallet.custody.protocol.JsonValue.JsonNull;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;

/**
 * Écrit en texte JSON une valeur lue par {@code StrictJson}.
 *
 * <p>Sert à garder un brouillon tel qu'il a été reçu, après lecture stricte. Ne sert jamais à
 * réécrire un contenu signé : ceux-là sont gardés dans leurs octets d'origine.
 */
public final class JsonText {

    private JsonText() {
    }

    public static String write(JsonValue value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(JsonValue value, StringBuilder out) {
        switch (value) {
            case JsonObject object -> {
                out.append('{');
                boolean first = true;
                for (Map.Entry<String, JsonValue> member : object.members().entrySet()) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    string(member.getKey(), out);
                    out.append(':');
                    write(member.getValue(), out);
                }
                out.append('}');
            }
            case JsonArray array -> {
                out.append('[');
                for (int i = 0; i < array.items().size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(array.items().get(i), out);
                }
                out.append(']');
            }
            case JsonString text -> string(text.value(), out);
            case JsonInt number -> out.append(number.value());
            case JsonBool bool -> out.append(bool.value());
            case JsonNull ignored -> out.append("null");
        }
    }

    /** Écrit une chaîne JSON, caractères de contrôle et guillemets échappés. */
    public static String quote(String text) {
        StringBuilder out = new StringBuilder();
        string(text, out);
        return out.toString();
    }

    private static void string(String text, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
