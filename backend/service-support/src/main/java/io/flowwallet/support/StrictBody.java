package io.flowwallet.support;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.JsonValue;
import io.flowwallet.custody.protocol.JsonValue.JsonArray;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.JsonValue.JsonString;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.custody.protocol.StrictJsonException;

/**
 * Corps d'une requête, lu en JSON strict et membre par membre.
 *
 * <p>Les serveurs ne confient pas ces corps à un convertisseur automatique : ils portent des
 * enveloppes signées, et la lecture doit être la même que celle du protocole (clés en double,
 * nombres flottants et membres inconnus refusés). Les enveloppes voyagent en base64url de leurs
 * octets exacts, comme dans les vecteurs de test.
 *
 * <p>Chaque membre lu est noté ; {@link #done()} refuse ensuite tout membre qui ne l'a pas été.
 */
public final class StrictBody {

    private final JsonObject object;
    private final String prefix;
    private final Set<String> read = new HashSet<>();

    private StrictBody(JsonObject object, String prefix) {
        this.object = object;
        this.prefix = prefix;
    }

    /**
     * Lit un corps de requête.
     *
     * @param body octets reçus
     * @param maxBytes taille maximale admise
     * @param prefix préfixe des codes de refus du service ({@code GW} ou {@code API})
     * @throws ApiException 413 {@code <préfixe>_REQUEST_TOO_LARGE} ou 400 {@code <préfixe>_REQUEST_INVALID}
     */
    public static StrictBody parse(byte[] body, int maxBytes, String prefix) {
        if (body == null || body.length > maxBytes) {
            throw new ApiException(413, prefix + "_REQUEST_TOO_LARGE");
        }
        try {
            return new StrictBody(StrictJson.parseObject(body), prefix);
        } catch (StrictJsonException e) {
            throw new ApiException(400, prefix + "_REQUEST_INVALID", e);
        }
    }

    private ApiException invalid() {
        return new ApiException(400, prefix + "_REQUEST_INVALID");
    }

    /** Vrai si le membre est présent. */
    public boolean has(String name) {
        return object.members().containsKey(name);
    }

    /** Chaîne obligatoire. */
    public String string(String name) {
        read.add(name);
        String value = object.string(name);
        if (value == null) {
            throw invalid();
        }
        return value;
    }

    /** Chaîne facultative ; {@code null} si le membre est absent. */
    public String optionalString(String name) {
        return has(name) ? string(name) : null;
    }

    /** Valeur JSON quelconque, obligatoire. */
    public JsonValue value(String name) {
        read.add(name);
        JsonValue value = object.members().get(name);
        if (value == null) {
            throw invalid();
        }
        return value;
    }

    /** Enveloppe signée : base64url de ses octets. */
    public byte[] envelope(String name) {
        return decode(string(name));
    }

    /** Liste d'enveloppes signées. */
    public List<byte[]> envelopes(String name, int maxItems) {
        read.add(name);
        if (!(object.members().get(name) instanceof JsonArray(List<JsonValue> items)) || items.size() > maxItems) {
            throw invalid();
        }
        List<byte[]> envelopes = new ArrayList<>();
        for (JsonValue item : items) {
            if (!(item instanceof JsonString(String text))) {
                throw invalid();
            }
            envelopes.add(decode(text));
        }
        return envelopes;
    }

    private byte[] decode(String text) {
        try {
            return Base64Url.decode(text);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    /** Refuse tout membre qui n'a pas été lu. */
    public void done() {
        if (!read.containsAll(object.members().keySet())) {
            throw invalid();
        }
    }
}
