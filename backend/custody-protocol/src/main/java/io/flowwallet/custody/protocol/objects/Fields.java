package io.flowwallet.custody.protocol.objects;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.JsonValue;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonBool;
import io.flowwallet.custody.protocol.JsonValue.JsonInt;
import io.flowwallet.custody.protocol.JsonValue.JsonNull;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;
import io.flowwallet.custody.protocol.ProtocolException;

/**
 * Lecture contrôlée des champs d'un objet JSON.
 *
 * <p>Chaque champ lu est noté ; {@link #done()} refuse ensuite tout champ qui n'a pas été lu.
 * Trois refus possibles : champ manquant, champ au mauvais type ou au mauvais format, champ
 * inconnu. Le détail de l'exception donne le chemin du champ.
 */
final class Fields {

    static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    static final Pattern ENTITY_ID = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    static final Pattern ADDRESS = Pattern.compile("0x[0-9a-f]{40}");
    static final Pattern DECIMAL = Pattern.compile("0|[1-9][0-9]{0,77}");
    static final Pattern POSITIVE_DECIMAL = Pattern.compile("[1-9][0-9]{0,77}");
    static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");

    private final JsonObject object;
    private final String path;
    private final Set<String> read = new HashSet<>();

    Fields(JsonObject object, String path) {
        this.object = object;
        this.path = path;
    }

    private String at(String name) {
        return path.isEmpty() ? name : path + "." + name;
    }

    ProtocolException format(String name) {
        return new ProtocolException(ErrorCode.OBJ_FIELD_FORMAT, at(name));
    }

    /** Marque un champ comme lu sans le contrôler (champs communs, déjà contrôlés par l'enveloppe). */
    void skip(String name) {
        read.add(name);
    }

    boolean has(String name) {
        return object.members().containsKey(name);
    }

    private JsonValue required(String name) throws ProtocolException {
        read.add(name);
        JsonValue value = object.members().get(name);
        if (value == null) {
            throw new ProtocolException(ErrorCode.OBJ_MISSING_FIELD, at(name));
        }
        return value;
    }

    /** Chaîne conforme à un motif. */
    String string(String name, Pattern pattern) throws ProtocolException {
        if (required(name) instanceof JsonString(String value) && pattern.matcher(value).matches()) {
            return value;
        }
        throw format(name);
    }

    /** Texte libre, borné en nombre de caractères Unicode. */
    String text(String name, int minLength, int maxLength) throws ProtocolException {
        if (required(name) instanceof JsonString(String value)) {
            int length = value.codePointCount(0, value.length());
            if (length >= minLength && length <= maxLength) {
                return value;
            }
        }
        throw format(name);
    }

    /** Texte libre facultatif ; {@code null} s'il est absent. */
    String optionalText(String name, int maxLength) throws ProtocolException {
        return has(name) ? text(name, 0, maxLength) : null;
    }

    /** Valeur parmi une liste fermée. */
    String oneOf(String name, String... allowed) throws ProtocolException {
        if (required(name) instanceof JsonString(String value)) {
            for (String candidate : allowed) {
                if (candidate.equals(value)) {
                    return value;
                }
            }
        }
        throw format(name);
    }

    /** Entier borné. */
    long integer(String name, long min, long max) throws ProtocolException {
        if (required(name) instanceof JsonInt(long value) && value >= min && value <= max) {
            return value;
        }
        throw format(name);
    }

    /** Date : entier positif ou nul. */
    long timestamp(String name) throws ProtocolException {
        return integer(name, 0, Long.MAX_VALUE);
    }

    boolean bool(String name) throws ProtocolException {
        if (required(name) instanceof JsonBool(boolean value)) {
            return value;
        }
        throw format(name);
    }

    /** Montant ou plafond : entier en chaîne décimale. */
    BigInteger decimal(String name, Pattern pattern) throws ProtocolException {
        return new BigInteger(string(name, pattern));
    }

    /** Empreinte, ou {@code null} si le champ vaut {@code null}. */
    String hashOrNull(String name) throws ProtocolException {
        if (required(name) instanceof JsonNull) {
            return null;
        }
        return string(name, HASH);
    }

    Fields object(String name) throws ProtocolException {
        if (required(name) instanceof JsonObject value) {
            return new Fields(value, at(name));
        }
        throw format(name);
    }

    /** Tableau borné en nombre d'éléments. */
    List<JsonValue> array(String name, int minItems, int maxItems) throws ProtocolException {
        if (required(name) instanceof JsonArray(List<JsonValue> items) && items.size() >= minItems && items.size() <= maxItems) {
            return items;
        }
        throw format(name);
    }

    /** Tableau d'objets ; chaque élément est rendu prêt à être lu. */
    List<Fields> objects(String name, int minItems, int maxItems) throws ProtocolException {
        List<Fields> result = new ArrayList<>();
        int index = 0;
        for (JsonValue item : array(name, minItems, maxItems)) {
            if (!(item instanceof JsonObject value)) {
                throw format(name);
            }
            result.add(new Fields(value, at(name) + "[" + index++ + "]"));
        }
        return result;
    }

    /** Tableau de chaînes conformes à un motif. */
    List<String> strings(String name, Pattern pattern, int minItems, int maxItems) throws ProtocolException {
        List<String> result = new ArrayList<>();
        for (JsonValue item : array(name, minItems, maxItems)) {
            if (!(item instanceof JsonString(String value)) || !pattern.matcher(value).matches()) {
                throw format(name);
            }
            result.add(value);
        }
        return result;
    }

    /** Tableau de chaînes toutes différentes. */
    List<String> distinctStrings(String name, Pattern pattern, int minItems, int maxItems) throws ProtocolException {
        List<String> result = strings(name, pattern, minItems, maxItems);
        if (new HashSet<>(result).size() != result.size()) {
            throw format(name);
        }
        return result;
    }

    /** Liste d'empreintes triée par ordre strictement croissant : une seule écriture par ensemble. */
    List<String> sortedHashes(String name, int minItems, int maxItems) throws ProtocolException {
        List<String> result = strings(name, HASH, minItems, maxItems);
        for (int i = 1; i < result.size(); i++) {
            if (result.get(i - 1).compareTo(result.get(i)) >= 0) {
                throw format(name);
            }
        }
        return result;
    }

    /** Refuse tout champ qui n'a pas été lu. */
    void done() throws ProtocolException {
        for (String name : object.members().keySet()) {
            if (!read.contains(name)) {
                throw new ProtocolException(ErrorCode.OBJ_UNKNOWN_FIELD, at(name));
            }
        }
    }
}
