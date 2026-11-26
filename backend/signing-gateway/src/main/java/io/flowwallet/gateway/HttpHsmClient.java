package io.flowwallet.gateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HexFormat;

import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.custody.protocol.StrictJsonException;
import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.api.HsmException.Reason;

/**
 * Le contrat {@link HsmClient} à travers l'interface HTTP du HSM (docs/API.md, section 1).
 *
 * <p>C'est le seul endroit du prototype qui détient le jeton d'accès au HSM. Un connecteur
 * Thales Luna prendrait la place de cette classe.
 */
final class HttpHsmClient implements HsmClient {

    private static final HexFormat HEX = HexFormat.of();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final String token;

    HttpHsmClient(String baseUrl, String token) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
    }

    @Override
    public String createKey() {
        return member(call("POST", "/hsm/v1/keys", ""), "keyRef");
    }

    @Override
    public byte[] publicKey(String keyRef) {
        return hex(member(call("GET", "/hsm/v1/keys/" + keyRef + "/public", null), "publicKey"));
    }

    @Override
    public byte[] signDigest(String keyRef, byte[] digest) {
        String body = "{\"digest\":\"" + HEX.formatHex(digest) + "\"}";
        return hex(member(call("POST", "/hsm/v1/keys/" + keyRef + "/sign", body), "signature"));
    }

    private JsonObject call(String method, String path, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<byte[]> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new HsmException(Reason.UNAVAILABLE, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HsmException(Reason.UNAVAILABLE, e);
        }
        JsonObject answer;
        try {
            answer = StrictJson.parseObject(response.body());
        } catch (StrictJsonException e) {
            throw new HsmException(Reason.UNAVAILABLE, e);
        }
        if (response.statusCode() / 100 == 2) {
            return answer;
        }
        throw new HsmException(reason(answer.string("error")));
    }

    private static Reason reason(String code) {
        if (code != null && code.startsWith("HSM_")) {
            try {
                return Reason.valueOf(code.substring("HSM_".length()));
            } catch (IllegalArgumentException e) {
                // code inconnu : traité comme une panne
            }
        }
        return Reason.UNAVAILABLE;
    }

    private static String member(JsonObject answer, String name) {
        String value = answer.string(name);
        if (value == null) {
            throw new HsmException(Reason.UNAVAILABLE);
        }
        return value;
    }

    private static byte[] hex(String text) {
        try {
            return HEX.parseHex(text);
        } catch (IllegalArgumentException e) {
            throw new HsmException(Reason.UNAVAILABLE, e);
        }
    }
}
