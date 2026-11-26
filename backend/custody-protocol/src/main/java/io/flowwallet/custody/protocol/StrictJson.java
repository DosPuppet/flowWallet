package io.flowwallet.custody.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonBool;
import io.flowwallet.custody.protocol.JsonValue.JsonInt;
import io.flowwallet.custody.protocol.JsonValue.JsonNull;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;

/**
 * Lecture JSON stricte (docs/PROTOCOL.md, section « JSON strict »).
 *
 * <p>Par rapport à la RFC 8259, sont refusés : l'UTF-8 invalide et la marque d'ordre des octets,
 * les clés en double, tout nombre qui n'est pas un entier écrit de façon unique dans l'intervalle
 * ±(2^53 − 1), les demi-codets isolés dans les chaînes, une imbrication de plus de
 * {@value #MAX_DEPTH} niveaux et tout texte après la valeur.
 *
 * <p>L'analyseur est écrit à la main, sans dépendance : il a le même découpage que celui de
 * TypeScript ({@code strict-json.ts}), et les vecteurs de {@code protocol/vectors/strict-json.json}
 * vérifient que les trois implémentations acceptent et refusent les mêmes entrées.
 */
public final class StrictJson {

    /** Nombre maximal de tableaux et d'objets imbriqués. */
    public static final int MAX_DEPTH = 32;

    /** Plus grand entier représentable sans perte par tous les langages du projet. */
    public static final long MAX_SAFE_INTEGER = (1L << 53) - 1;

    private final String text;
    private int pos;

    private StrictJson(String text) {
        this.text = text;
    }

    /**
     * Lit une valeur JSON stricte.
     *
     * @param utf8 les octets du texte
     * @throws StrictJsonException si l'entrée n'est pas du JSON strict
     */
    public static JsonValue parse(byte[] utf8) throws StrictJsonException {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(utf8))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new StrictJsonException("UTF-8 invalide");
        }
        StrictJson parser = new StrictJson(text);
        parser.skipWhitespace();
        JsonValue value = parser.readValue(0);
        parser.skipWhitespace();
        if (parser.pos != text.length()) {
            throw parser.error("texte après la valeur");
        }
        return value;
    }

    /** Lit une valeur et exige un objet. */
    public static JsonObject parseObject(byte[] utf8) throws StrictJsonException {
        if (parse(utf8) instanceof JsonObject object) {
            return object;
        }
        throw new StrictJsonException("un objet est attendu");
    }

    private StrictJsonException error(String message) {
        return new StrictJsonException(message + " (position " + pos + ")");
    }

    private void skipWhitespace() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return;
            }
            pos++;
        }
    }

    private char peek() throws StrictJsonException {
        if (pos >= text.length()) {
            throw error("fin de texte inattendue");
        }
        return text.charAt(pos);
    }

    private void expectLiteral(String literal) throws StrictJsonException {
        if (!text.startsWith(literal, pos)) {
            throw error("valeur inattendue");
        }
        pos += literal.length();
    }

    private JsonValue readValue(int depth) throws StrictJsonException {
        char c = peek();
        switch (c) {
            case '{':
                return readObject(depth);
            case '[':
                return readArray(depth);
            case '"':
                return new JsonString(readString());
            case 't':
                expectLiteral("true");
                return new JsonBool(true);
            case 'f':
                expectLiteral("false");
                return new JsonBool(false);
            case 'n':
                expectLiteral("null");
                return JsonNull.INSTANCE;
            default:
                if (c == '-' || (c >= '0' && c <= '9')) {
                    return readInteger();
                }
                throw error("valeur inattendue");
        }
    }

    private JsonObject readObject(int depth) throws StrictJsonException {
        if (depth >= MAX_DEPTH) {
            throw error("imbrication trop profonde");
        }
        pos++; // '{'
        Map<String, JsonValue> members = new LinkedHashMap<>();
        skipWhitespace();
        if (peek() == '}') {
            pos++;
            return new JsonObject(members);
        }
        while (true) {
            skipWhitespace();
            if (peek() != '"') {
                throw error("clé attendue");
            }
            String key = readString();
            if (members.containsKey(key)) {
                throw error("clé en double");
            }
            skipWhitespace();
            if (peek() != ':') {
                throw error("« : » attendu");
            }
            pos++;
            skipWhitespace();
            members.put(key, readValue(depth + 1));
            skipWhitespace();
            char c = peek();
            pos++;
            if (c == '}') {
                return new JsonObject(members);
            }
            if (c != ',') {
                throw error("« , » ou « } » attendu");
            }
        }
    }

    private JsonArray readArray(int depth) throws StrictJsonException {
        if (depth >= MAX_DEPTH) {
            throw error("imbrication trop profonde");
        }
        pos++; // '['
        List<JsonValue> items = new ArrayList<>();
        skipWhitespace();
        if (peek() == ']') {
            pos++;
            return new JsonArray(items);
        }
        while (true) {
            skipWhitespace();
            items.add(readValue(depth + 1));
            skipWhitespace();
            char c = peek();
            pos++;
            if (c == ']') {
                return new JsonArray(items);
            }
            if (c != ',') {
                throw error("« , » ou « ] » attendu");
            }
        }
    }

    private String readString() throws StrictJsonException {
        pos++; // guillemet ouvrant
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = peek();
            pos++;
            if (c == '"') {
                break;
            }
            if (c < 0x20) {
                throw error("caractère de contrôle dans une chaîne");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char escape = peek();
            pos++;
            switch (escape) {
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case '/' -> out.append('/');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> out.append(readHex4());
                default -> throw error("échappement inconnu");
            }
        }
        // Un demi-codet doit toujours aller par paire (haut puis bas).
        for (int i = 0; i < out.length(); i++) {
            char c = out.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= out.length() || !Character.isLowSurrogate(out.charAt(i + 1))) {
                    throw error("demi-codet isolé dans une chaîne");
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                throw error("demi-codet isolé dans une chaîne");
            }
        }
        return out.toString();
    }

    private char readHex4() throws StrictJsonException {
        if (pos + 4 > text.length()) {
            throw error("échappement \\u incomplet");
        }
        int value = 0;
        for (int i = 0; i < 4; i++) {
            int digit = Character.digit(text.charAt(pos + i), 16);
            // Character.digit accepte des chiffres non ASCII : on les écarte.
            if (digit < 0 || text.charAt(pos + i) > 'f') {
                throw error("échappement \\u mal formé");
            }
            value = value * 16 + digit;
        }
        pos += 4;
        return (char) value;
    }

    private JsonInt readInteger() throws StrictJsonException {
        int start = pos;
        if (text.charAt(pos) == '-') {
            pos++;
        }
        int digitsStart = pos;
        while (pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9') {
            pos++;
        }
        int digits = pos - digitsStart;
        if (digits == 0) {
            throw error("chiffre attendu");
        }
        if (digits > 1 && text.charAt(digitsStart) == '0') {
            throw error("zéro en tête d'un entier");
        }
        if (pos < text.length()) {
            char next = text.charAt(pos);
            if (next == '.' || next == 'e' || next == 'E') {
                throw error("nombre non entier refusé");
            }
        }
        String literal = text.substring(start, pos);
        if (literal.equals("-0")) {
            throw error("« -0 » refusé");
        }
        // 2^53 − 1 s'écrit avec 16 chiffres : au-delà, inutile de convertir.
        if (digits > 16) {
            throw error("entier hors de l'intervalle sûr");
        }
        long value = Long.parseLong(literal);
        if (Math.abs(value) > MAX_SAFE_INTEGER) {
            throw error("entier hors de l'intervalle sûr");
        }
        return new JsonInt(value);
    }
}
