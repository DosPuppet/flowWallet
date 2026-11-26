package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Le service démarre avec ses deux secrets et répond sur son point d'état, sans jeton. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class HsmSimulatorApplicationTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("hsm.access-token", () -> TestSecrets.ACCESS_TOKEN);
        registry.add("hsm.master-key", () -> TestSecrets.MASTER_KEY);
        registry.add("hsm.data-dir", () -> dataDir.toString());
    }

    @Value("${local.server.port}")
    private int port;

    @Test
    void statusEndpointAnswers() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/hsm/v1/status")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"service\":\"hsm-simulator\",\"status\":\"UP\"}");
    }
}
