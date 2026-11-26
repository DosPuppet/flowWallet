package io.flowwallet.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.support.ApiException;
import io.flowwallet.workflow.Gateway.ExecutionStatus;

/**
 * Le serveur de workflows à travers son interface HTTP, avec sa base PostgreSQL embarquée et une
 * passerelle de test dont on règle les réponses.
 *
 * <p>Ces tests portent sur ce que le serveur fait des réponses de la passerelle et sur ses propres
 * contrôles (sessions, rôles, états). Les objets signés viennent des vecteurs de
 * {@code protocol/vectors/transactions.json} ; l'horloge est réglée sur leur instant. Le parcours
 * complet avec la vraie passerelle, le vrai HSM et un nœud est joué par l'outillage Python.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class WorkflowApiTest {

    private static final String BOOTSTRAP_CODE = "code-d-initialisation-de-test-0123456789";
    private static final String PUBLIC_URL = "http://localhost:8081";
    private static final long NOW = 1_795_002_500L;
    private static final JsonObject TRANSACTIONS = Vectors.load("transactions.json");
    private static final JsonObject NOMINAL = Vectors.objects(TRANSACTIONS, "cases").stream()
            .filter(c -> "ok-nominal".equals(c.string("name")))
            .findFirst()
            .orElseThrow();

    private static final FakeGateway GATEWAY = new FakeGateway();
    private static final MutableClock CLOCK = new MutableClock();

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("workflow.gateway.access-token", () -> "jeton-de-la-passerelle-inutilise-en-test-01");
        registry.add("workflow.bootstrap-code", () -> BOOTSTRAP_CODE);
        registry.add("workflow.public-url", () -> PUBLIC_URL);
        registry.add("workflow.track-interval-ms", () -> "3600000");
        registry.add("flowwallet.database.data-dir", () -> dataDir.resolve("pg").toString());
    }

    /** La passerelle et l'horloge sont remplacées ; tout le reste est le service tel qu'il tourne. */
    @TestConfiguration
    static class Doubles {

        @Bean
        @Primary
        Gateway testGateway() {
            return GATEWAY;
        }

        @Bean
        @Primary
        Clock testClock() {
            return CLOCK;
        }
    }

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ChainStore chains;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, String> tokens = new HashMap<>();

    @BeforeEach
    void reset() {
        jdbc.sql("""
                truncate audit, tx_object, tx_validation, tx, draft_approval, draft, session, auth_challenge,
                    enrolment, invitation, bootstrap_proposal, config_approval, config_version""").update();
        chains.reload();
        GATEWAY.reset();
        CLOCK.set(NOW);
        tokens.clear();
    }

    // --- Outils ----------------------------------------------------------------------------------

    private record Answer(int status, JsonObject body) {

        String error() {
            return body.string("error");
        }

        String string(String name) {
            return body.string(name);
        }
    }

    private Answer call(String method, String path, String authorization, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        String text = response.body();
        String object = text.startsWith("{") ? text : "{\"list\":" + (text.isEmpty() ? "null" : text) + "}";
        return new Answer(response.statusCode(), StrictJson.parseObject(object.getBytes(StandardCharsets.UTF_8)));
    }

    /** Appel sous la session d'une personne, qui se connecte au besoin. */
    private Answer as(String who, String method, String path, String body) throws Exception {
        if (!tokens.containsKey(who)) {
            String challenge = call("POST", "/api/auth/challenge", null, "").string("challenge");
            Answer login = call("POST", "/api/auth/login", null,
                    "{\"login\":\"" + TestSigner.login(who, PUBLIC_URL, challenge, CLOCK.instant().getEpochSecond()) + "\"}");
            assertThat(login.status()).as("connexion de " + who).isEqualTo(200);
            tokens.put(who, login.string("token"));
        }
        return call(method, path, "Bearer " + tokens.get(who), body);
    }

    private static JsonObject chainStep(String chain, int index) {
        return Vectors.objects(Vectors.object(Vectors.object(TRANSACTIONS, "chains"), chain), "steps").get(index);
    }

    private static String member(String name, String envelope) {
        return "{\"" + name + "\":\"" + envelope + "\"}";
    }

    /** Signataire d'une enveloppe des vecteurs. */
    private static String signerOf(String envelope) throws Exception {
        JsonObject parsed = StrictJson.parseObject(Base64Url.decode(envelope));
        return StrictJson.parseObject(Base64Url.decode(parsed.string("payload"))).string("signer");
    }

    private Answer bootstrap() throws Exception {
        return call("POST", "/api/bootstrap", "Bootstrap " + BOOTSTRAP_CODE, member("config", chainStep("base", 0).string("config")));
    }

    /** Fige un brouillon avec une version des vecteurs et la fait approuver par ses signataires. */
    private Answer publishVersion(String chain, int index) throws Exception {
        JsonObject step = chainStep(chain, index);
        long id = as("alice", "POST", "/api/config/drafts", "{\"content\":{}}").body().integer("id");
        Answer last = as("alice", "POST", "/api/config/drafts/" + id + "/freeze", member("config", step.string("config")));
        assertThat(last.status()).as("gel").isEqualTo(200);
        for (String approval : Vectors.strings(step, "approvals")) {
            last = as(signerOf(approval), "POST", "/api/config/drafts/" + id + "/approvals", member("approval", approval));
        }
        return last;
    }

    private void initialise() throws Exception {
        assertThat(bootstrap().string("state")).isEqualTo("INITIALIZED");
        assertThat(publishVersion("base", 1).string("status")).isEqualTo("PUBLISHED");
    }

    private static final String INTENT = NOMINAL.string("intent");

    private String intentHash() throws Exception {
        return as("bruno", "GET", "/api/transactions", null).body().members().get("list") == null
                ? null
                : Vectors.objects(as("bruno", "GET", "/api/transactions", null).body(), "list").getFirst().string("intentHash");
    }

    /** Crée la transaction nominale des vecteurs et la fait valider jusqu'à « prête à envoyer ». */
    private String readyToSend() throws Exception {
        Answer created = as("bruno", "POST", "/api/transactions", member("intent", INTENT));
        assertThat(created.status()).isEqualTo(200);
        String hash = created.string("intentHash");
        Answer last = created;
        for (String validation : Vectors.strings(NOMINAL, "validations")) {
            last = as(signerOf(validation), "POST", "/api/transactions/" + hash + "/validations", member("validation", validation));
            assertThat(last.status()).isEqualTo(200);
        }
        assertThat(last.string("state")).isEqualTo("READY_TO_SEND");
        return hash;
    }

    private Answer send(String hash) throws Exception {
        return as("fanny", "POST", "/api/transactions/" + hash + "/send-order", member("sendOrder", NOMINAL.string("sendOrder")));
    }

    private String state(String hash) throws Exception {
        return Vectors.object(as("bruno", "GET", "/api/transactions/" + hash, null).body(), "summary").string("state");
    }

    private List<String> auditCodes(String event) {
        return jdbc.sql("select code from audit where event = ? order by id").param(event).query(String.class).list();
    }

    // --- Accès -----------------------------------------------------------------------------------

    @Test
    void everythingButAFewOpenPathsNeedsASession() throws Exception {
        initialise();

        for (String path : List.of("/api/tasks", "/api/transactions", "/api/config", "/api/config/drafts", "/api/audit", "/api/auth/me", "/api/unknown")) {
            Answer answer = call("GET", path, null, null);
            assertThat(answer.status()).as(path).isEqualTo(401);
            assertThat(answer.error()).isEqualTo("API_UNAUTHORIZED");
        }
        assertThat(call("POST", "/api/transactions", "Bearer " + "0".repeat(64), member("intent", INTENT)).status()).isEqualTo(401);
        assertThat(call("POST", "/api/invitations", null, "{\"personId\":\"bruno\"}").status()).isEqualTo(401);
        assertThat(call("GET", "/api/enrolments", null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/api/status", null, null).status()).isEqualTo(200);
        assertThat(call("GET", "/api/bootstrap", null, null).string("state")).isEqualTo("INITIALIZED");
        assertThat(auditCodes("ACCES")).isNotEmpty().containsOnly("API_UNAUTHORIZED");
    }

    @Test
    void requestBodiesAreReadStrictly() throws Exception {
        initialise();

        assertThat(as("bruno", "POST", "/api/transactions", "pas du JSON").error()).isEqualTo("API_REQUEST_INVALID");
        assertThat(as("bruno", "POST", "/api/transactions", "{\"intent\":\"" + INTENT + "\",\"priority\":1}").error()).isEqualTo("API_REQUEST_INVALID");
        assertThat(as("bruno", "POST", "/api/transactions", "{\"intent\":\"" + INTENT + "\",\"intent\":\"" + INTENT + "\"}").error()).isEqualTo("API_REQUEST_INVALID");
        assertThat(as("bruno", "POST", "/api/transactions", "{}").error()).isEqualTo("API_REQUEST_INVALID");
        assertThat(as("alice", "POST", "/api/config/drafts", "{\"content\":[]}").error()).isEqualTo("API_REQUEST_INVALID");
        assertThat(as("alice", "POST", "/api/invitations", "{\"personId\":\"Pas Un Identifiant\"}").error()).isEqualTo("API_REQUEST_INVALID");
    }

    // --- Initialisation --------------------------------------------------------------------------

    @Test
    void initialVersionIsOnlyAcceptedOnceTheGatewayAgrees() throws Exception {
        GATEWAY.publishRefusal = new ApiException(422, "CFG_ANCHOR_MISMATCH");
        Answer proposed = bootstrap();
        GATEWAY.publishRefusal = ApiCodes.gatewayUnavailable(null);
        Answer unreachable = bootstrap();

        assertThat(proposed.string("state")).isEqualTo("PROPOSED");
        assertThat(proposed.string("gatewayError")).isEqualTo("CFG_ANCHOR_MISMATCH");
        assertThat(unreachable.string("gatewayError")).isEqualTo("API_GATEWAY_UNAVAILABLE");
        assertThat(chains.chain()).isEmpty();
        assertThat(call("POST", "/api/auth/challenge", null, "").status()).isEqualTo(200);

        GATEWAY.publishRefusal = null;
        Answer accepted = bootstrap();

        assertThat(accepted.string("state")).isEqualTo("INITIALIZED");
        assertThat(accepted.string("anchor")).isEqualTo(Vectors.object(Vectors.object(TRANSACTIONS, "chains"), "base").string("anchor"));
        assertThat(bootstrap().error()).isEqualTo("API_ALREADY_INITIALIZED");
        assertThat(jdbc.sql("select count(*) from bootstrap_proposal").query(Long.class).single()).isZero();
    }

    @Test
    void bootstrapNeedsTheBootstrapCodeAndAValidInitialVersion() throws Exception {
        String initial = member("config", chainStep("base", 0).string("config"));
        String notInitial = member("config", chainStep("base", 1).string("config"));

        assertThat(call("POST", "/api/bootstrap", null, initial).error()).isEqualTo("API_BOOTSTRAP_CODE");
        assertThat(call("POST", "/api/bootstrap", "Bootstrap mauvais-code-0123456789-0123456789abcd", initial).error()).isEqualTo("API_BOOTSTRAP_CODE");
        assertThat(call("POST", "/api/bootstrap", "Bearer " + BOOTSTRAP_CODE, initial).error()).isEqualTo("API_BOOTSTRAP_CODE");
        assertThat(call("POST", "/api/bootstrap", "Bootstrap " + BOOTSTRAP_CODE, notInitial).error()).isEqualTo("CFG_INITIAL_FORM");
        assertThat(call("POST", "/api/bootstrap", "Bootstrap " + BOOTSTRAP_CODE, member("config", INTENT)).error()).isEqualTo("ENV_TYPE_UNEXPECTED");
        assertThat(GATEWAY.publishedApprovalCounts).isEmpty();
        assertThat(auditCodes("INITIALISATION")).containsExactly("API_BOOTSTRAP_CODE", "API_BOOTSTRAP_CODE", "API_BOOTSTRAP_CODE", "CFG_INITIAL_FORM", "ENV_TYPE_UNEXPECTED");
    }

    // --- Brouillons ------------------------------------------------------------------------------

    @Test
    void versionRefusedByTheGatewayStaysFrozenAndCanBePresentedAgain() throws Exception {
        bootstrap();
        GATEWAY.publishRefusal = new ApiException(422, "GW_HSM_KEY_UNKNOWN");

        Answer refused = publishVersion("base", 1);

        assertThat(refused.status()).isEqualTo(200);
        assertThat(refused.string("status")).isEqualTo("FROZEN");
        assertThat(refused.string("error")).isEqualTo("GW_HSM_KEY_UNKNOWN");
        assertThat(chains.requireChain().head().seq()).isZero();

        GATEWAY.publishRefusal = null;
        Answer published = as("albert", "POST", "/api/config/drafts/" + refused.body().integer("id") + "/publication", "");

        assertThat(published.string("status")).isEqualTo("PUBLISHED");
        assertThat(published.string("error")).isNull();
        assertThat(chains.requireChain().head().seq()).isEqualTo(1);
        assertThat(GATEWAY.publishedApprovalCounts).containsExactly(0, 2);
    }

    @Test
    void approvalsAreCountedOncePerAdministratorAndComeFromTheirOwnSession() throws Exception {
        bootstrap();
        JsonObject step = chainStep("base", 1);
        long id = as("alice", "POST", "/api/config/drafts", "{\"content\":{\"note\":\"v1\"}}").body().integer("id");
        String byAlice = Vectors.strings(step, "approvals").stream().filter(a -> uncheckedSigner(a).equals("alice")).findFirst().orElseThrow();
        String byAlbert = Vectors.strings(step, "approvals").stream().filter(a -> uncheckedSigner(a).equals("albert")).findFirst().orElseThrow();

        // Tant que le brouillon n'est pas figé, il n'y a rien à approuver.
        assertThat(as("alice", "POST", "/api/config/drafts/" + id + "/approvals", member("approval", byAlice)).error()).isEqualTo("API_DRAFT_STATE");
        as("alice", "POST", "/api/config/drafts/" + id + "/freeze", member("config", step.string("config")));

        Answer relayed = as("albert", "POST", "/api/config/drafts/" + id + "/approvals", member("approval", byAlice));
        Answer first = as("alice", "POST", "/api/config/drafts/" + id + "/approvals", member("approval", byAlice));
        Answer again = as("alice", "POST", "/api/config/drafts/" + id + "/approvals", member("approval", byAlice));
        Answer wrongObject = as("albert", "POST", "/api/config/drafts/" + id + "/approvals", member("approval", step.string("config")));

        assertThat(relayed.error()).isEqualTo("API_SIGNER_MISMATCH");
        assertThat(first.string("status")).isEqualTo("FROZEN");
        assertThat(again.error()).isEqualTo("CFG_APPROVAL_DUPLICATE");
        assertThat(wrongObject.error()).isEqualTo("ENV_TYPE_UNEXPECTED");
        assertThat(as("albert", "POST", "/api/config/drafts/" + id + "/publication", "").error()).isEqualTo("CFG_QUORUM_NOT_MET");
        assertThat(chains.requireChain().head().seq()).isZero();

        assertThat(as("albert", "POST", "/api/config/drafts/" + id + "/approvals", member("approval", byAlbert)).string("status")).isEqualTo("PUBLISHED");
    }

    private static String uncheckedSigner(String envelope) {
        try {
            return signerOf(envelope);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void otherFrozenDraftsBecomeObsoleteWhenAVersionIsPublished() throws Exception {
        bootstrap();
        JsonObject step = chainStep("base", 1);
        long other = as("alice", "POST", "/api/config/drafts", "{\"content\":{}}").body().integer("id");
        as("alice", "POST", "/api/config/drafts/" + other + "/freeze", member("config", step.string("config")));

        publishVersion("base", 1);

        assertThat(as("alice", "GET", "/api/config/drafts/" + other, null).string("status")).isEqualTo("OBSOLETE");
        String approval = Vectors.strings(step, "approvals").getFirst();
        assertThat(as(signerOf(approval), "POST", "/api/config/drafts/" + other + "/approvals", member("approval", approval)).error()).isEqualTo("API_DRAFT_STATE");
        // Une version qui ne suit pas la version courante ne peut plus être figée.
        long late = as("alice", "POST", "/api/config/drafts", "{\"content\":{}}").body().integer("id");
        assertThat(as("alice", "POST", "/api/config/drafts/" + late + "/freeze", member("config", step.string("config"))).error()).isEqualTo("CFG_SEQ");
    }

    // --- Transactions ----------------------------------------------------------------------------

    @Test
    void transientGatewayRefusalLeavesTheTransactionReadyToSend() throws Exception {
        initialise();
        String hash = readyToSend();

        GATEWAY.submitRefusal = new ApiException(409, "GW_EXECUTION_PENDING");
        Answer busy = send(hash);
        GATEWAY.submitRefusal = new ApiException(422, "GW_FEE_ABOVE_CAP");
        Answer fees = send(hash);
        GATEWAY.submitRefusal = ApiCodes.gatewayUnavailable(null);
        Answer down = send(hash);

        assertThat(List.of(busy.status(), fees.status(), down.status())).containsExactly(409, 422, 503);
        assertThat(List.of(busy.error(), fees.error(), down.error())).containsExactly("GW_EXECUTION_PENDING", "GW_FEE_ABOVE_CAP", "API_GATEWAY_UNAVAILABLE");
        assertThat(state(hash)).isEqualTo("READY_TO_SEND");

        // Le même ordre d'envoi, représenté, passe.
        GATEWAY.submitRefusal = null;
        Answer sent = send(hash);

        assertThat(sent.status()).isEqualTo(200);
        assertThat(sent.string("state")).isEqualTo("SENT");
        assertThat(GATEWAY.submitted).hasSize(1);
        assertThat(GATEWAY.submitted.getFirst().validations()).hasSize(3);
        assertThat(auditCodes("ENVOI")).containsExactly("GW_EXECUTION_PENDING", "GW_FEE_ABOVE_CAP", "API_GATEWAY_UNAVAILABLE", "OK");
    }

    @Test
    void transactionFollowsTheExecutionReportedByTheGateway() throws Exception {
        initialise();
        String hash = readyToSend();
        GATEWAY.status = new ExecutionStatus("RESERVED", null, null, null);

        assertThat(send(hash).string("state")).isEqualTo("SENDING");
        GATEWAY.status = new ExecutionStatus("BROADCAST", null, "0x" + "cd".repeat(32), null);
        assertThat(state(hash)).isEqualTo("SENT");
        GATEWAY.status = new ExecutionStatus("CONFIRMED", null, "0x" + "cd".repeat(32), "0x" + "cd".repeat(32));
        Answer confirmed = as("bruno", "GET", "/api/transactions/" + hash, null);

        assertThat(Vectors.object(confirmed.body(), "summary").string("state")).isEqualTo("CONFIRMED");
        assertThat(Vectors.object(confirmed.body(), "summary").string("txHash")).isEqualTo("0x" + "cd".repeat(32));
        assertThat(confirmed.string("sendOrder")).isEqualTo(NOMINAL.string("sendOrder"));
        // Une transaction envoyée ne s'annule plus et ne se renvoie plus.
        assertThat(send(hash).error()).isEqualTo("API_TRANSACTION_STATE");
    }

    @Test
    void executionAbandonedByTheGatewayFailsTheTransactionWithItsCode() throws Exception {
        initialise();
        String hash = readyToSend();
        GATEWAY.status = new ExecutionStatus("ABORTED", "GW_SIGNATURE_MISMATCH", null, null);

        Answer sent = send(hash);

        assertThat(sent.string("state")).isEqualTo("FAILED");
        assertThat(sent.string("failureCode")).isEqualTo("GW_SIGNATURE_MISMATCH");
    }

    @Test
    void transactionWhoseConfigurationChangedIsClosedWithoutReachingTheGateway() throws Exception {
        initialise();
        String hash = readyToSend();
        // Entre-temps, les administrateurs désactivent le compte.
        assertThat(publishVersion("account-deactivated", 2).string("status")).isEqualTo("PUBLISHED");

        Answer refused = send(hash);

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.error()).isEqualTo("TX_CONFIG_CHANGED_ACCOUNT");
        assertThat(GATEWAY.submitted).isEmpty();
        Answer detail = as("bruno", "GET", "/api/transactions/" + hash, null);
        assertThat(Vectors.object(detail.body(), "summary").string("state")).isEqualTo("FAILED");
        assertThat(Vectors.object(detail.body(), "summary").string("failureCode")).isEqualTo("TX_CONFIG_CHANGED_ACCOUNT");
    }

    @Test
    void transactionExpiresWithItsIntent() throws Exception {
        initialise();
        Answer created = as("bruno", "POST", "/api/transactions", member("intent", INTENT));
        String hash = created.string("intentHash");
        String byChloe = Vectors.strings(NOMINAL, "validations").getFirst();

        CLOCK.set(created.body().integer("exp"));

        assertThat(as("chloe", "POST", "/api/transactions/" + hash + "/validations", member("validation", byChloe)).error()).isEqualTo("API_TRANSACTION_STATE");
        assertThat(state(hash)).isEqualTo("EXPIRED");
        assertThat(Vectors.objects(as("chloe", "GET", "/api/tasks", null).body(), "list")).isEmpty();
    }

    @Test
    void tasksFollowTheWorkflowStepByStep() throws Exception {
        initialise();
        String hash = as("bruno", "POST", "/api/transactions", member("intent", INTENT)).string("intentHash");
        List<String> validations = Vectors.strings(NOMINAL, "validations");

        // Étape 1 : le groupe B (chloe, clara, basile) ; ni le créateur, ni les autres groupes.
        assertThat(taskKinds("chloe")).containsExactly("VALIDATE 1");
        assertThat(taskKinds("clara")).containsExactly("VALIDATE 1");
        assertThat(taskKinds("bruno")).isEmpty();
        assertThat(taskKinds("david")).isEmpty();
        assertThat(taskKinds("fanny")).isEmpty();

        as("chloe", "POST", "/api/transactions/" + hash + "/validations", member("validation", validations.get(0)));

        // Étape 2 : le groupe C (david, emma, eric, clara) ; chloe a déjà agi.
        assertThat(taskKinds("chloe")).isEmpty();
        assertThat(taskKinds("clara")).containsExactly("VALIDATE 2");
        assertThat(taskKinds("emma")).containsExactly("VALIDATE 2");

        as("david", "POST", "/api/transactions/" + hash + "/validations", member("validation", validations.get(1)));
        as("emma", "POST", "/api/transactions/" + hash + "/validations", member("validation", validations.get(2)));

        // Prête à envoyer : le groupe d'envoi (fanny, felix, eric).
        assertThat(taskKinds("emma")).isEmpty();
        assertThat(taskKinds("felix")).containsExactly("SEND null");
        assertThat(taskKinds("fanny")).containsExactly("SEND null");
        assertThat(taskKinds("alice")).isEmpty();
    }

    private List<String> taskKinds(String who) throws Exception {
        return Vectors.objects(as(who, "GET", "/api/tasks", null).body(), "list").stream()
                .map(task -> task.string("kind") + " " + task.integer("step"))
                .toList();
    }

    @Test
    void personRemovedFromTheConfigurationLosesTheirSession() throws Exception {
        initialise();
        assertThat(as("emma", "GET", "/api/auth/me", null).string("signer")).isEqualTo("emma");

        publishVersion("user-removed", 2);

        assertThat(call("GET", "/api/auth/me", "Bearer " + tokens.get("emma"), null).status()).isEqualTo(401);
        assertThat(call("GET", "/api/auth/me", "Bearer " + tokens.get("alice"), null).status()).isEqualTo(200);
    }

    @Test
    void chainAndTransactionsSurviveARestart() throws Exception {
        initialise();
        String hash = readyToSend();
        String head = chains.requireChain().head().hash();

        chains.reload();

        assertThat(chains.requireChain().head().hash()).isEqualTo(head);
        assertThat(state(hash)).isEqualTo("READY_TO_SEND");
        assertThat(intentHash()).isEqualTo(hash);
    }
}
