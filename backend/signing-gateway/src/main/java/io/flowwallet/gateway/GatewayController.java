package io.flowwallet.gateway;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.flowwallet.chain.evm.SignatureAssembler;
import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.gateway.ConfigStore.StoredVersion;
import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.support.ApiException;
import io.flowwallet.support.StrictBody;

/**
 * Interface HTTP de la passerelle (docs/API.md, section 2).
 *
 * <p>Les corps de requête sont lus en JSON strict, membre par membre ; les enveloppes signées y
 * voyagent en base64url de leurs octets exacts.
 */
@RestController
@RequestMapping("/gateway/v1")
class GatewayController {

    private static final int MAX_BODY = AccessFilter.MAX_BODY_BYTES;
    private static final int MAX_ENVELOPES = 64;
    private static final String PREFIX = "GW";

    private final ConfigStore config;
    private final ExecutionService executions;
    private final GatewayJournal journal;
    private final HsmClient hsm;
    private final NodeRegistry nodes;
    private final GatewayProperties properties;

    GatewayController(
            ConfigStore config,
            ExecutionService executions,
            GatewayJournal journal,
            HsmClient hsm,
            NodeRegistry nodes,
            GatewayProperties properties) {
        this.config = config;
        this.executions = executions;
        this.journal = journal;
        this.hsm = hsm;
        this.nodes = nodes;
        this.properties = properties;
    }

    // --- Configuration -------------------------------------------------------------------------

    /** Une version de la chaîne, telle qu'elle a été reçue. */
    record VersionView(int seq, String hash, String envelope, List<String> approvals) {

        static VersionView of(StoredVersion version) {
            return new VersionView(
                    version.seq(),
                    version.hash(),
                    Base64Url.encode(version.envelope()),
                    version.approvals().stream().map(Base64Url::encode).toList());
        }
    }

    /** La chaîne entière : de quoi la revérifier soi-même depuis l'ancre. */
    record ChainView(String anchor, List<VersionView> versions) {
    }

    /** Publie la version initiale ou la version suivante de la configuration. */
    @PostMapping("/config-versions")
    Map<String, Object> publish(@RequestBody byte[] body) throws ProtocolException {
        StrictBody request = StrictBody.parse(body, MAX_BODY, PREFIX);
        byte[] configEnvelope = request.envelope("config");
        List<byte[]> approvals = request.envelopes("approvals", MAX_ENVELOPES);
        request.done();
        try {
            ConfigVersion version = config.publish(configEnvelope, approvals);
            journal.record("PUBLICATION", GatewayCodes.OK, version.hash(), "version " + version.seq());
            return Map.of("seq", version.seq(), "hash", version.hash());
        } catch (ProtocolException e) {
            journal.record("PUBLICATION", e.code().name(), null, e.getMessage());
            throw e;
        } catch (ApiException e) {
            journal.record("PUBLICATION", e.code(), null, null);
            throw e;
        }
    }

    /** La version que la passerelle tient pour courante. Lecture publique. */
    @GetMapping("/config/head")
    VersionView head() {
        List<StoredVersion> versions = config.versions();
        if (versions.isEmpty()) {
            throw new ApiException(404, GatewayCodes.NOT_INITIALIZED);
        }
        return VersionView.of(versions.getLast());
    }

    /** Toutes les versions, avec leurs approbations. Lecture publique. */
    @GetMapping("/config-versions")
    ChainView versions() {
        return new ChainView(properties.anchor(), config.versions().stream().map(VersionView::of).toList());
    }

    // --- Clés et comptes -----------------------------------------------------------------------

    /** Clé créée dans le HSM, avec l'adresse Ethereum à inscrire dans la configuration. */
    record KeyView(String keyRef, String publicKey, String address) {
    }

    /** Crée une clé dans le HSM pour un futur compte. */
    @PostMapping("/keys")
    KeyView createKey() {
        try {
            String keyRef = hsm.createKey();
            byte[] publicKey = hsm.publicKey(keyRef);
            String address = SignatureAssembler.addressOf(publicKey);
            journal.record("CLE", GatewayCodes.OK, null, keyRef + " " + address);
            return new KeyView(keyRef, HexFormat.of().formatHex(publicKey), address);
        } catch (HsmException e) {
            journal.record("CLE", GatewayCodes.HSM_UNAVAILABLE, null, e.code());
            throw new ApiException(503, GatewayCodes.HSM_UNAVAILABLE, e);
        }
    }

    /** Solde d'une adresse sur un réseau de la configuration, en wei. */
    @GetMapping("/accounts/{address}/balance")
    Map<String, String> balance(@PathVariable String address, @RequestParam String network) {
        if (!address.matches("0x[0-9a-f]{40}")) {
            throw new ApiException(400, "GW_REQUEST_INVALID");
        }
        try {
            return Map.of("address", address, "network", network, "balanceWei", nodes.node(network).balance(address).toString());
        } catch (IOException e) {
            throw new ApiException(503, GatewayCodes.NODE_UNAVAILABLE, e);
        }
    }

    // --- Exécutions ----------------------------------------------------------------------------

    /** Ce que l'appelant voit d'une exécution. */
    record ExecutionView(
            String intentHash, String state, String code, String address, long chainId, String nonce,
            int attempts, String txHash, String confirmedTxHash) {

        static ExecutionView of(Execution execution) {
            return new ExecutionView(
                    execution.intentHash(),
                    execution.state().name(),
                    execution.code(),
                    execution.address(),
                    execution.chainId(),
                    execution.nonce().toString(),
                    execution.attempts().size(),
                    execution.latest().txHash(),
                    execution.confirmedTxHash());
        }
    }

    /** Présente un dossier d'autorisation. */
    @PostMapping("/executions")
    ExecutionView submit(@RequestBody byte[] body) throws ProtocolException {
        StrictBody request = StrictBody.parse(body, MAX_BODY, PREFIX);
        Dossier dossier = new Dossier(
                request.envelope("intent"), request.envelopes("validations", MAX_ENVELOPES), request.envelope("sendOrder"));
        request.done();
        return ExecutionView.of(executions.submit(dossier));
    }

    /** Où en est l'exécution d'une intention. */
    @GetMapping("/executions/{intentHash}")
    ExecutionView execution(@PathVariable String intentHash) {
        return ExecutionView.of(executions.advance(intentHash));
    }

    /** Remplace la transaction d'une exécution bloquée : même nonce, frais relevés. */
    @PostMapping("/executions/{intentHash}/replacement")
    ExecutionView replace(@PathVariable String intentHash) {
        return ExecutionView.of(executions.replace(intentHash));
    }

    // --- Journal -------------------------------------------------------------------------------

    /** Lignes du journal, par numéro croissant, après le numéro donné. */
    @GetMapping("/journal")
    List<GatewayJournal.Entry> journal(@RequestParam(defaultValue = "0") long after) {
        return journal.entries(after);
    }
}
