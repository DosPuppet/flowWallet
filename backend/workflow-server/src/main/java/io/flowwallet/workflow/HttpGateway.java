package io.flowwallet.workflow;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.custody.protocol.StrictJsonException;
import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.support.ApiException;

/** La passerelle à travers son interface HTTP (docs/API.md, section 2). */
final class HttpGateway implements Gateway {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final String token;

    HttpGateway(String baseUrl, String token) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
    }

    @Override
    public void publish(byte[] configEnvelope, List<byte[]> approvalEnvelopes) {
        call("POST", "/gateway/v1/config-versions",
                "{\"config\":\"" + Base64Url.encode(configEnvelope) + "\",\"approvals\":" + array(approvalEnvelopes) + "}");
    }

    @Override
    public CreatedKey createKey() {
        JsonObject key = call("POST", "/gateway/v1/keys", "");
        return new CreatedKey(key.string("keyRef"), key.string("publicKey"), key.string("address"));
    }

    @Override
    public ExecutionStatus submit(Dossier dossier) {
        return status(call("POST", "/gateway/v1/executions",
                "{\"intent\":\"" + Base64Url.encode(dossier.intent())
                        + "\",\"validations\":" + array(dossier.validations())
                        + ",\"sendOrder\":\"" + Base64Url.encode(dossier.sendOrder()) + "\"}"));
    }

    @Override
    public ExecutionStatus execution(String intentHash) {
        return status(call("GET", "/gateway/v1/executions/" + intentHash, null));
    }

    @Override
    public String balance(String address, String network) {
        return call("GET", "/gateway/v1/accounts/" + address + "/balance?network=" + network, null).string("balanceWei");
    }

    private static ExecutionStatus status(JsonObject execution) {
        return new ExecutionStatus(
                execution.string("state"), execution.string("code"), execution.string("txHash"), execution.string("confirmedTxHash"));
    }

    private static String array(List<byte[]> envelopes) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < envelopes.size(); i++) {
            json.append(i == 0 ? "\"" : ",\"").append(Base64Url.encode(envelopes.get(i))).append('"');
        }
        return json.append(']').toString();
    }

    private JsonObject call(String method, String path, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<byte[]> response;
        JsonObject answer;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            answer = StrictJson.parseObject(response.body());
        } catch (IOException | StrictJsonException e) {
            throw ApiCodes.gatewayUnavailable(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiCodes.gatewayUnavailable(e);
        }
        if (response.statusCode() / 100 == 2) {
            return answer;
        }
        String code = answer.string("error");
        // Le refus de la passerelle est relayé tel quel : même statut, même code.
        throw new ApiException(response.statusCode(), code == null ? "API_GATEWAY_UNAVAILABLE" : code);
    }
}
