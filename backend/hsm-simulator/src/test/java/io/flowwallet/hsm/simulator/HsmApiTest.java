package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.api.HsmException.Reason;

/**
 * Critère d'acceptation du lot 2, à travers l'interface HTTP : les trois opérations du contrat
 * fonctionnent, aucune opération d'export, d'import ou de suppression n'existe, et tout appel
 * sans jeton est refusé.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class HsmApiTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final String DIGEST = "ab".repeat(32);
    private static final String UNKNOWN_KEY = "ref-00000000000000000000000000000000";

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

    @Autowired
    private RequestMappingHandlerMapping routes;

    private final HttpClient http = HttpClient.newHttpClient();
    private HsmClient hsm;

    @BeforeEach
    void connect() {
        hsm = new HttpHsmClient("http://127.0.0.1:" + port, TestSecrets.ACCESS_TOKEN);
    }

    /** Appel HTTP brut ; {@code authorization} nul : pas d'en-tête. */
    private HttpResponse<String> call(String method, String path, String authorization, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> authorized(String method, String path, String body) throws Exception {
        return call(method, path, "Bearer " + TestSecrets.ACCESS_TOKEN, body);
    }

    private List<String> journal() throws Exception {
        return Files.readAllLines(dataDir.resolve("journal.jsonl"));
    }

    // --- Les trois opérations ------------------------------------------------------------------

    @Test
    void theThreeOperationsWorkThroughHttp() {
        String keyRef = hsm.createKey();
        byte[] publicKey = hsm.publicKey(keyRef);
        byte[] signature = hsm.signDigest(keyRef, HEX.parseHex(DIGEST));

        assertThat(keyRef).matches("ref-[0-9a-f]{32}");
        assertThat(publicKey).hasSize(65).startsWith(0x04);
        assertThat(signature).hasSize(64);
        assertThat(Secp256k1.verify(publicKey, HEX.parseHex(DIGEST), signature)).isTrue();
    }

    @Test
    void answersAreLowercaseHexWithTheExpectedShape() throws Exception {
        HttpResponse<String> created = authorized("POST", "/hsm/v1/keys", "");
        String keyRef = created.body().replaceAll(".*\"keyRef\":\"([^\"]+)\".*", "$1");
        HttpResponse<String> publicKey = authorized("GET", "/hsm/v1/keys/" + keyRef + "/public", null);
        HttpResponse<String> signed = authorized("POST", "/hsm/v1/keys/" + keyRef + "/sign", "{\"digest\":\"" + DIGEST + "\"}");

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).matches("\\{\"keyRef\":\"ref-[0-9a-f]{32}\"}");
        assertThat(publicKey.statusCode()).isEqualTo(200);
        assertThat(publicKey.body()).matches("\\{\"keyRef\":\"" + keyRef + "\",\"publicKey\":\"04[0-9a-f]{128}\"}");
        assertThat(signed.statusCode()).isEqualTo(200);
        assertThat(signed.body()).matches("\\{\"signature\":\"[0-9a-f]{128}\"}");
    }

    @Test
    void unknownKeyIsRefused() throws Exception {
        assertThatThrownBy(() -> hsm.publicKey(UNKNOWN_KEY))
                .isInstanceOf(HsmException.class).extracting(e -> ((HsmException) e).reason()).isEqualTo(Reason.KEY_UNKNOWN);
        HttpResponse<String> response = authorized("POST", "/hsm/v1/keys/" + UNKNOWN_KEY + "/sign", "{\"digest\":\"" + DIGEST + "\"}");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).isEqualTo("{\"error\":\"HSM_KEY_UNKNOWN\"}");
    }

    @ParameterizedTest(name = "condensat refusé : {0}")
    @ValueSource(strings = {
        "{\"digest\":\"abcd\"}",
        "{\"digest\":\"ABABABABABABABABABABABABABABABABABABABABABABABABABABABABABABABAB\"}",
        "{\"digest\":\"0xabababababababababababababababababababababababababababababababab\"}",
        "{\"digest\":\"zzabababababababababababababababababababababababababababababababab\"}",
        "{\"digest\":null}",
        "{}"
    })
    void malformedDigestIsRefused(String body) throws Exception {
        String keyRef = hsm.createKey();

        HttpResponse<String> response = authorized("POST", "/hsm/v1/keys/" + keyRef + "/sign", body);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).isEqualTo("{\"error\":\"HSM_DIGEST_INVALID\"}");
    }

    @ParameterizedTest(name = "requête refusée : {0}")
    @ValueSource(strings = {
        "pas du JSON",
        "",
        "[]",
        "{\"digest\":\"abababababababababababababababababababababababababababababababab\",\"export\":true}",
        "{\"digest\":12}"
    })
    void malformedRequestIsRefused(String body) throws Exception {
        String keyRef = hsm.createKey();

        HttpResponse<String> response = authorized("POST", "/hsm/v1/keys/" + keyRef + "/sign", body);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).isIn("{\"error\":\"HSM_REQUEST_INVALID\"}", "{\"error\":\"HSM_DIGEST_INVALID\"}");
    }

    // --- Appel sans jeton refusé ---------------------------------------------------------------

    @ParameterizedTest(name = "{0} {1} sans jeton")
    @CsvSource({
        "POST, /hsm/v1/keys",
        "GET, /hsm/v1/keys/ref-00000000000000000000000000000000/public",
        "POST, /hsm/v1/keys/ref-00000000000000000000000000000000/sign",
        "GET, /hsm/v1/keys",
        "DELETE, /hsm/v1/keys/ref-00000000000000000000000000000000",
        "GET, /hsm/v1/unknown",
        "POST, /hsm/v1/status",
        "GET, /hsm/v1/status/",
        "GET, /hsm/v1/status;x=1",
        "GET, /error",
        "GET, /"
    })
    void callWithoutTokenIsRefused(String method, String path) throws Exception {
        long before = journal().size();

        HttpResponse<String> response = call(method, path, null, "POST".equals(method) ? "{}" : null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).isEqualTo("{\"error\":\"HSM_UNAUTHORIZED\"}");
        assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(journal()).hasSize((int) before + 1).last().asString().contains("REFUSED_UNAUTHORIZED");
    }

    @ParameterizedTest(name = "en-tête refusé : {0}")
    @ValueSource(strings = {
        "Bearer mauvais-jeton-0123456789abcdef-0123456789",
        "Bearer ",
        "Bearer jeton-de-test-0123456789abcdef-012345678",
        "Bearer jeton-de-test-0123456789abcdef-0123456789x",
        "bearer jeton-de-test-0123456789abcdef-0123456789",
        "Basic amV0b246amV0b24=",
        "jeton-de-test-0123456789abcdef-0123456789"
    })
    void wrongTokenIsRefused(String authorization) throws Exception {
        HttpResponse<String> response = call("POST", "/hsm/v1/keys", authorization, "");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void tokenIsAcceptedInTheHeaderOnly() throws Exception {
        HttpResponse<String> inQuery = call("POST", "/hsm/v1/keys?access_token=" + TestSecrets.ACCESS_TOKEN, null, "");
        HttpResponse<String> inBody = call("POST", "/hsm/v1/keys", null, "{\"token\":\"" + TestSecrets.ACCESS_TOKEN + "\"}");

        assertThat(inQuery.statusCode()).isEqualTo(401);
        assertThat(inBody.statusCode()).isEqualTo(401);
    }

    @Test
    void refusedCallCreatesNoKeyAndSignsNothing() throws Exception {
        String keyRef = hsm.createKey();
        String storeBefore = Files.readString(dataDir.resolve("keystore.json")).replaceAll("\"check\" : \"[0-9a-f]+\"", "");

        HttpResponse<String> create = call("POST", "/hsm/v1/keys", "Bearer mauvais-jeton-0123456789abcdef-0123456789", "");
        HttpResponse<String> sign = call("POST", "/hsm/v1/keys/" + keyRef + "/sign", null, "{\"digest\":\"" + DIGEST + "\"}");

        assertThat(create.statusCode()).isEqualTo(401);
        assertThat(sign.statusCode()).isEqualTo(401);
        assertThat(sign.body()).doesNotContain("signature");
        assertThat(Files.readString(dataDir.resolve("keystore.json")).replaceAll("\"check\" : \"[0-9a-f]+\"", "")).isEqualTo(storeBefore);
    }

    // --- Ni export, ni import, ni suppression --------------------------------------------------

    @Test
    void serviceExposesExactlyFourRoutes() {
        Set<String> exposed = new TreeSet<>();
        routes.getHandlerMethods().keySet().forEach(mapping -> {
            for (String pattern : mapping.getPatternValues()) {
                if (!pattern.startsWith("/error")) {
                    exposed.add(mapping.getMethodsCondition().getMethods() + " " + pattern);
                }
            }
        });

        assertThat(exposed).containsExactly(
                "[GET] /hsm/v1/keys/{keyRef}/public",
                "[GET] /hsm/v1/status",
                "[POST] /hsm/v1/keys",
                "[POST] /hsm/v1/keys/{keyRef}/sign");
    }

    @ParameterizedTest(name = "{0} {1} avec le jeton")
    @CsvSource({
        "GET, /hsm/v1/keys",
        "GET, /hsm/v1/keys/{key}",
        "GET, /hsm/v1/keys/{key}/private",
        "GET, /hsm/v1/keys/{key}/export",
        "POST, /hsm/v1/keys/{key}/export",
        "POST, /hsm/v1/keys/import",
        "PUT, /hsm/v1/keys/{key}",
        "PATCH, /hsm/v1/keys/{key}",
        "DELETE, /hsm/v1/keys/{key}",
        "DELETE, /hsm/v1/keys",
        "DELETE, /hsm/v1/keys/{key}/public",
        "PUT, /hsm/v1/keys/{key}/public"
    })
    void noExportImportOrDeletionEvenWithTheToken(String method, String path) throws Exception {
        String keyRef = hsm.createKey();
        byte[] publicKey = hsm.publicKey(keyRef);
        String body = "GET".equals(method) || "DELETE".equals(method) ? null : "{\"privateKey\":\"" + "01".repeat(32) + "\"}";

        HttpResponse<String> response = authorized(method, path.replace("{key}", keyRef), body);

        assertThat(response.statusCode()).isIn(404, 405);
        assertThat(response.body()).doesNotContain("privateKey").doesNotContain("ciphertext");
        // La clé est toujours là, inchangée, et signe toujours.
        assertThat(hsm.publicKey(keyRef)).isEqualTo(publicKey);
        assertThat(Secp256k1.verify(publicKey, HEX.parseHex(DIGEST), hsm.signDigest(keyRef, HEX.parseHex(DIGEST)))).isTrue();
    }

    // --- Journal et magasin ----------------------------------------------------------------------

    @Test
    void operationsAreJournaledAndTheJournalHoldsNoSecret() throws Exception {
        String keyRef = hsm.createKey();
        hsm.publicKey(keyRef);
        hsm.signDigest(keyRef, HEX.parseHex(DIGEST));
        call("POST", "/hsm/v1/keys", null, "");

        List<String> lines = journal();
        String all = String.join("\n", lines);

        assertThat(lines.subList(lines.size() - 4, lines.size())).satisfiesExactly(
                line -> assertThat(line).contains("KEY_CREATED").contains(keyRef),
                line -> assertThat(line).contains("PUBLIC_KEY_READ").contains(keyRef),
                line -> assertThat(line).contains("DIGEST_SIGNED").contains(keyRef).contains(DIGEST),
                line -> assertThat(line).contains("REFUSED_UNAUTHORIZED").contains("POST /hsm/v1/keys"));
        assertThat(all).doesNotContain(TestSecrets.ACCESS_TOKEN).doesNotContain(TestSecrets.MASTER_KEY);
        // La chaîne du journal se vérifie en le rouvrant.
        assertThat(new Journal(dataDir.resolve("journal.jsonl"), Clock.systemUTC()).size()).isEqualTo(lines.size());
    }

    @Test
    void keysAreEncryptedAtRest() throws Exception {
        String keyRef = hsm.createKey();

        String store = Files.readString(dataDir.resolve("keystore.json"));

        assertThat(store).contains(keyRef).contains(HEX.formatHex(hsm.publicKey(keyRef))).contains("ciphertext");
        // Le magasin se rouvre avec la clé maîtresse, et avec elle seule.
        assertThat(new EncryptedKeyStore(dataDir.resolve("keystore.json"), HEX.parseHex(TestSecrets.MASTER_KEY), new java.security.SecureRandom()).contains(keyRef)).isTrue();
        assertThatThrownBy(() -> new EncryptedKeyStore(dataDir.resolve("keystore.json"), HEX.parseHex(TestSecrets.OTHER_MASTER_KEY), new java.security.SecureRandom()))
                .isInstanceOf(IllegalStateException.class);
    }
}
