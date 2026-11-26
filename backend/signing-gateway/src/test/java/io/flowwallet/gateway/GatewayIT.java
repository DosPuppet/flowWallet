package io.flowwallet.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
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

import io.flowwallet.chain.evm.EvmRpc;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.StrictJson;
import io.flowwallet.hsm.api.HsmClient;

/**
 * La passerelle de bout en bout, à travers son interface HTTP : base PostgreSQL embarquée, nœud
 * anvil réel, HSM de test en mémoire.
 *
 * <p>Les dossiers sont ceux des vecteurs de {@code protocol/vectors/transactions.json}, construits
 * par l'outillage Python : chaque dossier refusé doit l'être par la passerelle avec le code
 * attendu, et chaque dossier accepté doit donner un transfert sur le nœud.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayIT {

    private static final String TOKEN = "jeton-du-serveur-de-workflows-0123456789";
    private static final String RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    private static final String TEN_ETH = "0x8ac7230489e80000";
    private static final long NOW = 1_795_002_500L;
    private static final JsonObject TRANSACTIONS = Vectors.load("transactions.json");
    private static final JsonObject KEYS = Vectors.load("keys.json");
    private static final String ACCOUNT = Vectors.object(Vectors.object(KEYS, "accounts"), "hsm-key-1").string("address");

    /** Chaînes que la passerelle doit refuser de publier, alors que les règles seules les admettent. */
    private static final Set<String> NOT_PUBLISHABLE = Set.of("account-key");

    private static final AnvilNode NODE = startNode();
    private static final TestHsm HSM = new TestHsm();
    private static final MutableClock CLOCK = new MutableClock();

    @TempDir
    static Path dataDir;

    private static AnvilNode startNode() {
        try {
            return new AnvilNode();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopNode() {
        NODE.close();
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gateway.anchor", () -> Vectors.object(Vectors.object(TRANSACTIONS, "chains"), "base").string("anchor"));
        registry.add("gateway.access-token", () -> TOKEN);
        registry.add("gateway.hsm.access-token", () -> "jeton-du-hsm-inutilise-en-test-0123456789");
        registry.add("gateway.networks.local.rpc-url", NODE::url);
        registry.add("gateway.resume-interval-ms", () -> "3600000");
        registry.add("gateway.resume-initial-delay-ms", () -> "3600000");
        registry.add("flowwallet.database.data-dir", () -> dataDir.resolve("pg").toString());
    }

    /** Le HSM et l'horloge sont remplacés ; tout le reste est le service tel qu'il tourne. */
    @TestConfiguration
    static class Doubles {

        @Bean
        @Primary
        HsmClient testHsm() {
            for (Map.Entry<String, io.flowwallet.custody.protocol.JsonValue> key : Vectors.object(KEYS, "accounts").members().entrySet()) {
                HSM.load(key.getKey(), ((JsonObject) key.getValue()).string("privateKey"));
            }
            return HSM;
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
    private ConfigStore configStore;

    @Autowired
    private ExecutionService executions;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() throws Exception {
        jdbc.sql("truncate journal, execution_attempt, execution, config_approval, config_version").update();
        configStore.reload();
        HSM.unavailable = false;
        HSM.signWithInstead = null;
        CLOCK.set(NOW);
        NODE.setAutomine(true);
        NODE.setBaseFee("0x3b9aca00");
        NODE.setBalance(ACCOUNT, TEN_ETH);
    }

    // --- Outils ----------------------------------------------------------------------------------

    private record Answer(int status, JsonObject body) {

        String error() {
            return body.string("error");
        }

        String state() {
            return body.string("state");
        }
    }

    private Answer call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        byte[] bytes = response.body();
        JsonObject parsed = bytes.length > 0 && bytes[0] == '{'
                ? StrictJson.parseObject(bytes)
                : StrictJson.parseObject("{\"list\":%s}".formatted(new String(bytes, StandardCharsets.UTF_8).isEmpty() ? "null" : new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
        return new Answer(response.statusCode(), parsed);
    }

    private Answer post(String path, String body) throws Exception {
        return call("POST", path, TOKEN, body);
    }

    private Answer get(String path) throws Exception {
        return call("GET", path, TOKEN, null);
    }

    private static JsonObject chain(String name) {
        return Vectors.object(Vectors.object(TRANSACTIONS, "chains"), name);
    }

    private static String publication(JsonObject step) {
        return "{\"config\":\"" + step.string("config") + "\",\"approvals\":" + Vectors.jsonArray(Vectors.strings(step, "approvals")) + "}";
    }

    /** Publie toutes les versions d'une chaîne ; rend la réponse à la dernière. */
    private Answer publishChain(String name) throws Exception {
        Answer last = null;
        for (JsonObject step : Vectors.objects(chain(name), "steps")) {
            last = post("/gateway/v1/config-versions", publication(step));
            if (last.status() != 200) {
                return last;
            }
        }
        return last;
    }

    private static JsonObject dossierCase(String name) {
        return Vectors.objects(TRANSACTIONS, "cases").stream()
                .filter(c -> name.equals(c.string("name")))
                .findFirst()
                .orElseThrow();
    }

    private static String dossier(JsonObject testCase) {
        return "{\"intent\":\"" + testCase.string("intent")
                + "\",\"validations\":" + Vectors.jsonArray(Vectors.strings(testCase, "validations"))
                + ",\"sendOrder\":\"" + testCase.string("sendOrder") + "\"}";
    }

    private Answer submit(String caseName) throws Exception {
        return post("/gateway/v1/executions", dossier(dossierCase(caseName)));
    }

    private List<String> journalCodes(String event) {
        return jdbc.sql("select code from journal where event = ? order by id").param(event).query(String.class).list();
    }

    private BigInteger balance(String address) throws Exception {
        try (EvmRpc rpc = new EvmRpc(NODE.url())) {
            return rpc.balance(address);
        }
    }

    private BigInteger nonce(String address) throws Exception {
        try (EvmRpc rpc = new EvmRpc(NODE.url())) {
            return rpc.pendingNonce(address);
        }
    }

    // --- Contrôles 2 à 8 : les dossiers des vecteurs ----------------------------------------------

    @TestFactory
    Stream<DynamicTest> everyDossierOfTheVectorsGetsItsExpectedOutcome() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String chainName : Vectors.object(TRANSACTIONS, "chains").members().keySet()) {
            List<JsonObject> cases = Vectors.objects(TRANSACTIONS, "cases").stream()
                    .filter(c -> "dossier".equals(c.string("kind")) && chainName.equals(c.string("chain")))
                    .toList();
            tests.add(dynamicTest("chaîne " + chainName + " (" + cases.size() + " dossiers)", () -> {
                reset();
                Answer published = publishChain(chainName);
                if (NOT_PUBLISHABLE.contains(chainName)) {
                    // La version 2 donne à un compte une clé que le HSM ne connaît pas : la passerelle le voit.
                    assertThat(published.status()).isEqualTo(422);
                    assertThat(published.error()).isEqualTo("GW_HSM_KEY_UNKNOWN");
                    assertThat(configStore.requireChain().head().seq()).isEqualTo(1);
                    return;
                }
                assertThat(published.status()).as("publication de la chaîne " + chainName).isEqualTo(200);
                for (JsonObject testCase : cases) {
                    CLOCK.set(testCase.integer("now"));
                    String name = testCase.string("name");

                    Answer answer = post("/gateway/v1/executions", dossier(testCase));

                    if ("OK".equals(testCase.string("expect"))) {
                        assertThat(answer.status()).as(name).isEqualTo(200);
                        assertThat(answer.state()).as(name).isIn("BROADCAST", "CONFIRMED");
                        // On laisse l'exécution se terminer : le compte est libre pour le dossier suivant.
                        String intentHash = answer.body().string("intentHash");
                        assertThat(get("/gateway/v1/executions/" + intentHash).state()).as(name).isEqualTo("CONFIRMED");
                    } else {
                        assertThat(answer.error()).as(name + " : " + testCase.string("description")).isEqualTo(testCase.string("expect"));
                        assertThat(answer.status()).as(name).isEqualTo(422);
                    }
                }
                // Rien n'est enregistré pour un dossier refusé : autant d'exécutions que de dossiers acceptés distincts.
                long accepted = cases.stream().filter(c -> "OK".equals(c.string("expect"))).map(c -> c.string("intent")).distinct().count();
                assertThat(jdbc.sql("select count(*) from execution").query(Long.class).single()).isEqualTo(accepted);
            }));
        }
        return tests.stream();
    }

    // --- Chaîne de configuration -------------------------------------------------------------------

    @Test
    void chainIsPublishedVersionByVersionAndReadPubliclyByTheApplications() throws Exception {
        assertThat(call("GET", "/gateway/v1/config/head", null, null).error()).isEqualTo("GW_NOT_INITIALIZED");

        Answer published = publishChain("cosmetic");
        Answer head = call("GET", "/gateway/v1/config/head", null, null);
        Answer versions = call("GET", "/gateway/v1/config-versions", null, null);

        assertThat(published.status()).isEqualTo(200);
        assertThat(published.body().integer("seq")).isEqualTo(2);
        assertThat(head.status()).isEqualTo(200);
        assertThat(head.body().integer("seq")).isEqualTo(2);
        assertThat(head.body().string("hash")).isEqualTo(published.body().string("hash"));
        assertThat(head.body().string("envelope")).isEqualTo(Vectors.objects(chain("cosmetic"), "steps").get(2).string("config"));
        assertThat(versions.body().string("anchor")).isEqualTo(chain("cosmetic").string("anchor"));
        assertThat(Vectors.objects(versions.body(), "versions")).hasSize(3);
        assertThat(journalCodes("PUBLICATION")).containsExactly("OK", "OK", "OK");
    }

    @Test
    void initialVersionMustBeTheAnchor() throws Exception {
        JsonObject foreign = Vectors.objects(Vectors.load("config-chains.json"), "cases").stream()
                .filter(c -> "ok-initial".equals(c.string("name")))
                .findFirst()
                .orElseThrow();

        Answer answer = post("/gateway/v1/config-versions", publication(Vectors.objects(foreign, "steps").getFirst()));

        assertThat(answer.status()).isEqualTo(422);
        assertThat(answer.error()).isEqualTo("CFG_ANCHOR_MISMATCH");
        assertThat(configStore.chain()).isEmpty();
        assertThat(journalCodes("PUBLICATION")).containsExactly("CFG_ANCHOR_MISMATCH");
    }

    @Test
    void versionWithoutItsQuorumIsRefusedAndTheHeadDoesNotMove() throws Exception {
        List<JsonObject> steps = Vectors.objects(chain("base"), "steps");
        post("/gateway/v1/config-versions", publication(steps.get(0)));
        String oneApproval = "{\"config\":\"" + steps.get(1).string("config") + "\",\"approvals\":"
                + Vectors.jsonArray(Vectors.strings(steps.get(1), "approvals").subList(0, 1)) + "}";

        Answer answer = post("/gateway/v1/config-versions", oneApproval);

        assertThat(answer.error()).isEqualTo("CFG_QUORUM_NOT_MET");
        assertThat(configStore.requireChain().head().seq()).isZero();
    }

    @Test
    void accountWhoseAddressIsNotTheOneOfItsHsmKeyIsRefused() throws Exception {
        JsonObject accounts = Vectors.object(KEYS, "accounts");
        // Dans le HSM, la référence du compte principal désigne maintenant une autre clé.
        HSM.load("hsm-key-1", Vectors.object(accounts, "hsm-key-3").string("privateKey"));
        try {
            Answer answer = publishChain("base");

            assertThat(answer.status()).isEqualTo(422);
            assertThat(answer.error()).isEqualTo("GW_ACCOUNT_KEY_MISMATCH");
            assertThat(configStore.requireChain().head().seq()).isZero();
            assertThat(journalCodes("PUBLICATION")).containsExactly("OK", "GW_ACCOUNT_KEY_MISMATCH");
        } finally {
            HSM.load("hsm-key-1", Vectors.object(accounts, "hsm-key-1").string("privateKey"));
        }
    }

    @Test
    void publishingAKnownVersionAgainChangesNothing() throws Exception {
        publishChain("base");

        Answer again = post("/gateway/v1/config-versions", publication(Vectors.objects(chain("base"), "steps").get(1)));

        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body().integer("seq")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from config_version").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void chainIsVerifiedAgainFromTheAnchorAtStartup() throws Exception {
        publishChain("base");
        String head = configStore.requireChain().head().hash();

        configStore.reload();
        assertThat(configStore.requireChain().head().hash()).isEqualTo(head);

        // Une main étrangère remplace la version 1 par la version 0 dans la base.
        jdbc.sql("update config_version set envelope = (select envelope from config_version where seq = 0) where seq = 1").update();
        assertThatThrownBy(configStore::reload)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refusée à la version 1");
    }

    // --- Contrôle 0 : appelant et requête ----------------------------------------------------------

    @Test
    void callsWithoutTheTokenAreRefusedAndJournaled() throws Exception {
        publishChain("base");
        String body = dossier(dossierCase("ok-nominal"));

        List<Answer> answers = List.of(
                call("POST", "/gateway/v1/executions", null, body),
                call("POST", "/gateway/v1/executions", "un-autre-jeton-0123456789-0123456789abcd", body),
                call("POST", "/gateway/v1/config-versions", null, "{}"),
                call("POST", "/gateway/v1/keys", null, ""),
                call("GET", "/gateway/v1/journal", null, null),
                call("GET", "/gateway/v1/accounts/" + ACCOUNT + "/balance?network=local", null, null),
                call("GET", "/gateway/v1/executions/" + "0".repeat(64), null, null),
                call("GET", "/gateway/v1/unknown", null, null));

        assertThat(answers).allSatisfy(answer -> {
            assertThat(answer.status()).isEqualTo(401);
            assertThat(answer.error()).isEqualTo("GW_UNAUTHORIZED");
        });
        assertThat(journalCodes("ACCES")).hasSize(answers.size()).containsOnly("GW_UNAUTHORIZED");
        assertThat(jdbc.sql("select count(*) from execution").query(Long.class).single()).isZero();
        assertThat(call("GET", "/gateway/v1/status", null, null).status()).isEqualTo(200);
    }

    @Test
    void requestBodiesAreReadStrictly() throws Exception {
        publishChain("base");
        String good = dossier(dossierCase("ok-nominal"));

        assertThat(post("/gateway/v1/executions", "pas du JSON").error()).isEqualTo("GW_REQUEST_INVALID");
        assertThat(post("/gateway/v1/executions", "[]").error()).isEqualTo("GW_REQUEST_INVALID");
        assertThat(post("/gateway/v1/executions", good.replace("{\"intent\"", "{\"dryRun\":true,\"intent\"")).error()).isEqualTo("GW_REQUEST_INVALID");
        assertThat(post("/gateway/v1/executions", good.replace("{\"intent\"", "{\"sendOrder\":\"e30\",\"intent\"")).error()).isEqualTo("GW_REQUEST_INVALID");
        assertThat(post("/gateway/v1/executions", good.replace("\"validations\":[", "\"validations\":[12,")).error()).isEqualTo("GW_REQUEST_INVALID");
        assertThat(post("/gateway/v1/executions", "{\"intent\":\"a=\",\"validations\":[],\"sendOrder\":\"e30\"}").error()).isEqualTo("GW_REQUEST_INVALID");
        assertThat(post("/gateway/v1/executions", "{\"intent\":\"" + "A".repeat(5_000_000) + "\"}").status()).isEqualTo(413);
        assertThat(jdbc.sql("select count(*) from execution").query(Long.class).single()).isZero();
    }

    // --- Contrôle 1 : une intention ne s'exécute qu'une fois ---------------------------------------

    @Test
    void sameDossierPresentedAgainReturnsTheRecordedExecutionWithoutASecondTransfer() throws Exception {
        publishChain("base");
        BigInteger before = balance(RECIPIENT);

        Answer first = submit("ok-nominal");
        Answer second = submit("ok-nominal");
        // Longtemps après, alors que l'intention est expirée : rien n'est rejugé.
        CLOCK.set(NOW + 1_000_000);
        Answer third = submit("ok-nominal");

        assertThat(List.of(first, second, third)).allSatisfy(answer -> assertThat(answer.status()).isEqualTo(200));
        assertThat(third.state()).isEqualTo("CONFIRMED");
        assertThat(third.body().string("confirmedTxHash")).isEqualTo(first.body().string("txHash"));
        assertThat(balance(RECIPIENT).subtract(before)).isEqualTo(new BigInteger("250000000000000000"));
        assertThat(nonce(ACCOUNT)).isEqualTo(new BigInteger(first.body().string("nonce")).add(BigInteger.ONE));
        assertThat(jdbc.sql("select count(*) from execution_attempt").query(Long.class).single()).isEqualTo(1);
    }

    // --- Contrôle 9 : frais et solde ---------------------------------------------------------------

    @Test
    void feesAboveTheCapAreRefusedBeforeAnyReservationAndTheSendOrderStaysUsable() throws Exception {
        publishChain("base");
        NODE.setBaseFee("0xdf8475800"); // 60 gwei : deux fois plus le pourboire dépasse le plafond de 100 gwei

        Answer refused = submit("ok-nominal");

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.error()).isEqualTo("GW_FEE_ABOVE_CAP");
        assertThat(jdbc.sql("select count(*) from execution").query(Long.class).single()).isZero();

        NODE.setBaseFee("0x3b9aca00");
        Answer accepted = submit("ok-nominal");

        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.state()).isIn("BROADCAST", "CONFIRMED");
        assertThat(journalCodes("DOSSIER")).containsExactly("GW_FEE_ABOVE_CAP", "OK");
    }

    @Test
    void insufficientBalanceIsRefusedBeforeAnyReservation() throws Exception {
        publishChain("base");
        NODE.setBalance(ACCOUNT, "0x0");

        Answer refused = submit("ok-nominal");

        assertThat(refused.error()).isEqualTo("GW_INSUFFICIENT_BALANCE");
        assertThat(jdbc.sql("select count(*) from execution").query(Long.class).single()).isZero();

        NODE.setBalance(ACCOUNT, TEN_ETH);
        assertThat(submit("ok-nominal").status()).isEqualTo(200);
    }

    // --- Contrôle 10 : une exécution à la fois par compte ------------------------------------------

    @Test
    void secondDossierIsRefusedWhileAFirstExecutionIsPending() throws Exception {
        publishChain("base");
        NODE.setAutomine(false);

        Answer first = submit("ok-nominal");
        Answer second = submit("ok-other-people");

        assertThat(first.state()).isEqualTo("BROADCAST");
        assertThat(second.status()).isEqualTo(409);
        assertThat(second.error()).isEqualTo("GW_EXECUTION_PENDING");

        NODE.mine();
        assertThat(get("/gateway/v1/executions/" + first.body().string("intentHash")).state()).isEqualTo("CONFIRMED");
        Answer retried = submit("ok-other-people");

        assertThat(retried.status()).isEqualTo(200);
        assertThat(new BigInteger(retried.body().string("nonce"))).isEqualTo(new BigInteger(first.body().string("nonce")).add(BigInteger.ONE));
    }

    // --- Contrôles 11 et 12 : HSM, enregistrement, diffusion ---------------------------------------

    @Test
    void executionWaitsForTheHsmAndResumesWhenItIsBack() throws Exception {
        publishChain("base");
        HSM.unavailable = true;

        Answer waiting = submit("ok-nominal");

        assertThat(waiting.status()).isEqualTo(200);
        assertThat(waiting.state()).isEqualTo("RESERVED");
        assertThat(waiting.body().string("txHash")).isNull();
        assertThat(journalCodes("SIGNATURE")).containsExactly("GW_HSM_UNAVAILABLE");

        HSM.unavailable = false;
        executions.resumeAll();

        Answer done = get("/gateway/v1/executions/" + waiting.body().string("intentHash"));
        assertThat(done.state()).isEqualTo("CONFIRMED");
        assertThat(done.body().string("nonce")).isEqualTo(waiting.body().string("nonce"));
    }

    @Test
    void signatureThatIsNotTheAccountsNeverReachesTheNode() throws Exception {
        publishChain("base");
        BigInteger nonceBefore = nonce(ACCOUNT);
        HSM.signWithInstead = "hsm-key-2";

        Answer aborted = submit("ok-nominal");

        assertThat(aborted.status()).isEqualTo(200);
        assertThat(aborted.state()).isEqualTo("ABORTED");
        assertThat(aborted.body().string("code")).isEqualTo("GW_SIGNATURE_MISMATCH");
        assertThat(nonce(ACCOUNT)).isEqualTo(nonceBefore);

        // L'intention est morte : la représenter ne la fait pas exécuter. Le compte, lui, est libre.
        HSM.signWithInstead = null;
        assertThat(submit("ok-nominal").state()).isEqualTo("ABORTED");
        assertThat(submit("ok-other-people").state()).isIn("BROADCAST", "CONFIRMED");
    }

    // --- Remplacement d'une transaction bloquée ----------------------------------------------------

    @Test
    void stuckTransactionIsReplacedWithTheSameNonceAndHigherFees() throws Exception {
        publishChain("base");
        NODE.setAutomine(false);
        BigInteger before = balance(RECIPIENT);
        Answer stuck = submit("ok-nominal");
        String intentHash = stuck.body().string("intentHash");

        Answer replaced = post("/gateway/v1/executions/" + intentHash + "/replacement", "");

        assertThat(replaced.status()).isEqualTo(200);
        assertThat(replaced.state()).isEqualTo("BROADCAST");
        assertThat(replaced.body().integer("attempts")).isEqualTo(2);
        assertThat(replaced.body().string("nonce")).isEqualTo(stuck.body().string("nonce"));
        assertThat(replaced.body().string("txHash")).isNotEqualTo(stuck.body().string("txHash"));
        List<BigInteger> fees = jdbc.sql("select max_fee from execution_attempt order by attempt")
                .query((row, n) -> row.getBigDecimal(1).toBigIntegerExact())
                .list();
        assertThat(fees.get(1)).isGreaterThan(fees.get(0)).isLessThanOrEqualTo(new BigInteger("100000000000"));

        NODE.mine();
        Answer confirmed = get("/gateway/v1/executions/" + intentHash);

        assertThat(confirmed.state()).isEqualTo("CONFIRMED");
        assertThat(confirmed.body().string("confirmedTxHash")).isEqualTo(replaced.body().string("txHash"));
        // Un seul des deux transferts a eu lieu.
        assertThat(balance(RECIPIENT).subtract(before)).isEqualTo(new BigInteger("250000000000000000"));
        assertThat(post("/gateway/v1/executions/" + intentHash + "/replacement", "").error()).isEqualTo("GW_NOT_REPLACEABLE");
        assertThat(journalCodes("REMPLACEMENT")).containsExactly("OK", "GW_NOT_REPLACEABLE");
    }

    @Test
    void replacementStaysUnderTheFeeCaps() throws Exception {
        publishChain("base");
        NODE.setAutomine(false);
        String intentHash = submit("ok-nominal").body().string("intentHash");
        NODE.setAutomine(false);
        // Les frais montent : remplacer demanderait plus que le plafond de 100 gwei.
        jdbc.sql("update execution_attempt set max_fee = 95000000000").update();

        Answer refused = post("/gateway/v1/executions/" + intentHash + "/replacement", "");

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.error()).isEqualTo("GW_FEE_ABOVE_CAP");
        assertThat(jdbc.sql("select count(*) from execution_attempt").query(Long.class).single()).isEqualTo(1);
        NODE.mine();
    }

    // --- Clés, soldes, journal ---------------------------------------------------------------------

    @Test
    void keyCreatedThroughTheGatewayComesWithItsAddress() throws Exception {
        Answer key = post("/gateway/v1/keys", "");

        assertThat(key.status()).isEqualTo(200);
        assertThat(key.body().string("keyRef")).startsWith("ref-");
        assertThat(key.body().string("publicKey")).matches("04[0-9a-f]{128}");
        assertThat(key.body().string("address")).matches("0x[0-9a-f]{40}");

        HSM.unavailable = true;
        assertThat(post("/gateway/v1/keys", "").error()).isEqualTo("GW_HSM_UNAVAILABLE");
    }

    @Test
    void balanceIsReadOnConfiguredNetworksOnly() throws Exception {
        Answer balance = get("/gateway/v1/accounts/" + ACCOUNT + "/balance?network=local");

        assertThat(balance.status()).isEqualTo(200);
        assertThat(balance.body().string("balanceWei")).isEqualTo("10000000000000000000");
        assertThat(get("/gateway/v1/accounts/" + ACCOUNT + "/balance?network=sepolia").error()).isEqualTo("GW_NETWORK_NOT_CONFIGURED");
        assertThat(get("/gateway/v1/accounts/0xABC/balance?network=local").error()).isEqualTo("GW_REQUEST_INVALID");
    }

    @Test
    void everyOutcomeLeavesItsCodeInTheJournal() throws Exception {
        publishChain("base");
        get("/gateway/v1/executions/" + submit("ok-nominal").body().string("intentHash"));
        submit("quorum-step-2-short");
        call("POST", "/gateway/v1/executions", null, "{}");

        Answer journal = get("/gateway/v1/journal");
        List<String> lines = Vectors.objects(journal.body(), "list").stream()
                .map(entry -> entry.string("event") + " " + entry.string("code"))
                .toList();

        assertThat(lines).containsSubsequence(
                "PUBLICATION OK", "PUBLICATION OK", "DOSSIER OK", "SIGNATURE OK", "BROADCAST OK", "CONFIRMATION OK",
                "DOSSIER TX_QUORUM_NOT_MET", "ACCES GW_UNAUTHORIZED");
        assertThat(get("/gateway/v1/executions/" + "0".repeat(64)).error()).isEqualTo("GW_EXECUTION_UNKNOWN");
    }
}
