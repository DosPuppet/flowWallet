package io.flowwallet.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/** Le service démarre et répond sur son point d'état. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SigningGatewayApplicationTest {

    @Value("${local.server.port}")
    private int port;

    @Test
    void statusEndpointAnswers() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/gateway/v1/status")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"service\":\"signing-gateway\"").contains("\"status\":\"UP\"");
    }
}
