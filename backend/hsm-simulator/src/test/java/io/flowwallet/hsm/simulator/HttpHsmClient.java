package io.flowwallet.hsm.simulator;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HexFormat;
import java.util.Map;

import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.api.HsmException.Reason;
import tools.jackson.databind.json.JsonMapper;

/**
 * Le contrat {@link HsmClient} joué à travers l'interface HTTP du HSM simulé, comme le fera la
 * passerelle au lot 3. Sert ici à prouver que le service tient le contrat de bout en bout.
 */
final class HttpHsmClient implements HsmClient {

    private static final HexFormat HEX = HexFormat.of();

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String baseUrl;
    private final String token;

    HttpHsmClient(String baseUrl, String token) {
        this.baseUrl = baseUrl;
        this.token = token;
    }

    @Override
    public String createKey() {
        return call("POST", "/hsm/v1/keys", "").get("keyRef");
    }

    @Override
    public byte[] publicKey(String keyRef) {
        return HEX.parseHex(call("GET", "/hsm/v1/keys/" + keyRef + "/public", null).get("publicKey"));
    }

    @Override
    public byte[] signDigest(String keyRef, byte[] digest) {
        String body = "{\"digest\":\"" + HEX.formatHex(digest) + "\"}";
        return HEX.parseHex(call("POST", "/hsm/v1/keys/" + keyRef + "/sign", body).get("signature"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> call(String method, String path, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, String> answer = json.readValue(response.body(), Map.class);
            if (response.statusCode() / 100 != 2) {
                throw new HsmException(Reason.valueOf(String.valueOf(answer.get("error")).substring("HSM_".length())));
            }
            return answer;
        } catch (IOException e) {
            throw new HsmException(Reason.UNAVAILABLE, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HsmException(Reason.UNAVAILABLE, e);
        }
    }
}
