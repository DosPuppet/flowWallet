package io.flowwallet.workflow;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.JsonValue.JsonObject;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.support.ApiException;
import io.flowwallet.support.JsonText;
import io.flowwallet.support.StrictBody;
import io.flowwallet.support.Tokens;
import io.flowwallet.workflow.ChainStore.StoredVersion;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Interface HTTP du serveur de workflows (docs/API.md, section 3).
 *
 * <p>Les corps de requête sont lus en JSON strict ; les enveloppes signées y voyagent en
 * base64url de leurs octets exacts. Chaque opération laisse une ligne au journal, avec son issue.
 */
@RestController
@RequestMapping("/api")
class ApiController {

    private static final int MAX_BODY = SessionFilter.MAX_BODY_BYTES;
    private static final String PREFIX = "API";

    private final Onboarding onboarding;
    private final Sessions sessions;
    private final ChainStore chains;
    private final Drafts drafts;
    private final Transactions transactions;
    private final Gateway gateway;
    private final AuditLog audit;

    ApiController(
            Onboarding onboarding, Sessions sessions, ChainStore chains, Drafts drafts, Transactions transactions,
            Gateway gateway, AuditLog audit) {
        this.onboarding = onboarding;
        this.sessions = sessions;
        this.chains = chains;
        this.drafts = drafts;
        this.transactions = transactions;
        this.gateway = gateway;
        this.audit = audit;
    }

    /** Le seul membre attendu d'un corps de requête : une enveloppe signée. */
    private static byte[] envelope(byte[] body, String member) {
        StrictBody request = StrictBody.parse(body, MAX_BODY, PREFIX);
        byte[] envelope = request.envelope(member);
        request.done();
        return envelope;
    }

    // --- Initialisation ------------------------------------------------------------------------

    @GetMapping("/bootstrap")
    Onboarding.BootstrapState bootstrapState() {
        return onboarding.state();
    }

    /** Propose la version initiale de la configuration ; exige le code d'initialisation. */
    @PostMapping("/bootstrap")
    Onboarding.BootstrapState bootstrap(HttpServletRequest http, @RequestBody byte[] body) throws ProtocolException {
        if (!onboarding.hasBootstrapCode(http.getHeader(HttpHeaders.AUTHORIZATION))) {
            audit.record(null, "INITIALISATION", "API_BOOTSTRAP_CODE", null, null);
            throw ApiCodes.bootstrapCode();
        }
        byte[] config = envelope(body, "config");
        return audit.audited(null, "INITIALISATION", null, () -> onboarding.bootstrap(config));
    }

    // --- Connexion -----------------------------------------------------------------------------

    @PostMapping("/auth/challenge")
    Sessions.Challenge challenge() {
        return sessions.challenge();
    }

    @PostMapping("/auth/login")
    Sessions.Opened login(@RequestBody byte[] body) throws ProtocolException {
        byte[] login = envelope(body, "login");
        return audit.audited(null, "CONNEXION", null, () -> sessions.login(login));
    }

    @PostMapping("/auth/logout")
    Map<String, String> logout(HttpServletRequest http) {
        Caller.of(http);
        sessions.logout(Tokens.bearer(http.getHeader(HttpHeaders.AUTHORIZATION)));
        return Map.of("status", "OK");
    }

    @GetMapping("/auth/me")
    Map<String, String> me(HttpServletRequest http) {
        Caller caller = Caller.of(http);
        return Map.of("signer", caller.personId(), "role", caller.role().name());
    }

    // --- Enrôlement ----------------------------------------------------------------------------

    /** Crée une invitation à s'enrôler pour une personne. */
    @PostMapping("/invitations")
    Map<String, String> invite(HttpServletRequest http, @RequestBody byte[] body) throws ProtocolException {
        Caller caller = Caller.admin(http);
        StrictBody request = StrictBody.parse(body, MAX_BODY, PREFIX);
        String personId = request.string("personId");
        request.done();
        String code = audit.audited(caller.personId(), "INVITATION", personId, () -> onboarding.invite(personId, caller.personId()));
        return Map.of("personId", personId, "code", code);
    }

    /** Dépose une demande d'enrôlement. Ouvert : celui qui s'enrôle n'a pas encore de clé inscrite. */
    @PostMapping("/enrolments")
    Map<String, String> enrol(@RequestBody byte[] body) throws ProtocolException {
        byte[] enrolment = envelope(body, "enrolment");
        return Map.of("personId", audit.audited(null, "ENROLEMENT", null, () -> onboarding.enrol(enrolment)));
    }

    /** Les demandes d'enrôlement reçues : pour un administrateur, ou avec le code d'initialisation tant que rien n'existe. */
    @GetMapping("/enrolments")
    List<Onboarding.EnrolmentView> enrolments(HttpServletRequest http) {
        boolean bootstrapping = chains.chain().isEmpty() && onboarding.hasBootstrapCode(http.getHeader(HttpHeaders.AUTHORIZATION));
        if (!bootstrapping) {
            Caller.admin(http);
        }
        return onboarding.enrolments();
    }

    // --- Configuration -------------------------------------------------------------------------

    /** Une version de la chaîne, telle qu'elle a été reçue. */
    record VersionView(int seq, String hash, String envelope, List<String> approvals) {

        static VersionView of(StoredVersion version) {
            return new VersionView(
                    version.seq(), version.hash(), Base64Url.encode(version.envelope()),
                    version.approvals().stream().map(Base64Url::encode).toList());
        }
    }

    /**
     * La chaîne de configuration telle que le serveur la connaît. Les applications lisent la
     * version courante auprès de la passerelle, qui fait foi ; cette copie sert à comparer.
     */
    @GetMapping("/config")
    Map<String, Object> config(HttpServletRequest http) {
        Caller.of(http);
        List<VersionView> versions = chains.versions().stream().map(VersionView::of).toList();
        return Map.of("anchor", chains.requireChain().versions().getFirst().hash(), "versions", versions);
    }

    /** Fait créer par la passerelle une clé du HSM pour un futur compte. */
    @PostMapping("/config/keys")
    Gateway.CreatedKey createKey(HttpServletRequest http) throws ProtocolException {
        Caller caller = Caller.admin(http);
        return audit.audited(caller.personId(), "CLE", null, gateway::createKey);
    }

    @GetMapping("/config/drafts")
    List<Drafts.DraftView> drafts(HttpServletRequest http) {
        Caller.admin(http);
        return drafts.list();
    }

    @GetMapping("/config/drafts/{id}")
    Drafts.DraftView draft(HttpServletRequest http, @PathVariable long id) {
        Caller.admin(http);
        return drafts.get(id);
    }

    private static String content(byte[] body) {
        StrictBody request = StrictBody.parse(body, MAX_BODY, PREFIX);
        if (!(request.value("content") instanceof JsonObject content)) {
            throw new ApiException(400, "API_REQUEST_INVALID");
        }
        request.done();
        return JsonText.write(content);
    }

    @PostMapping("/config/drafts")
    Drafts.DraftView createDraft(HttpServletRequest http, @RequestBody byte[] body) throws ProtocolException {
        Caller caller = Caller.admin(http);
        String content = content(body);
        return audit.audited(caller.personId(), "BROUILLON", null, () -> drafts.create(caller.personId(), content));
    }

    @PutMapping("/config/drafts/{id}")
    Drafts.DraftView updateDraft(HttpServletRequest http, @PathVariable long id, @RequestBody byte[] body) {
        Caller.admin(http);
        return drafts.update(id, content(body));
    }

    /** Fige un brouillon : l'auteur présente la version qu'il a signée. */
    @PostMapping("/config/drafts/{id}/freeze")
    Drafts.DraftView freeze(HttpServletRequest http, @PathVariable long id, @RequestBody byte[] body) throws ProtocolException {
        Caller caller = Caller.admin(http);
        byte[] config = envelope(body, "config");
        return audit.audited(caller.personId(), "GEL", "brouillon " + id, () -> drafts.freeze(id, caller, config));
    }

    /** Approuve un brouillon figé ; le quorum atteint, la version est présentée à la passerelle. */
    @PostMapping("/config/drafts/{id}/approvals")
    Drafts.DraftView approve(HttpServletRequest http, @PathVariable long id, @RequestBody byte[] body) throws ProtocolException {
        Caller caller = Caller.admin(http);
        byte[] approval = envelope(body, "approval");
        return audit.audited(caller.personId(), "APPROBATION", "brouillon " + id, () -> drafts.approve(id, caller, approval));
    }

    /** Présente de nouveau à la passerelle un brouillon qui a son quorum. */
    @PostMapping("/config/drafts/{id}/publication")
    Drafts.DraftView publish(HttpServletRequest http, @PathVariable long id) throws ProtocolException {
        Caller caller = Caller.admin(http);
        return audit.audited(caller.personId(), "PUBLICATION", "brouillon " + id, () -> drafts.publish(id));
    }

    // --- Comptes -------------------------------------------------------------------------------

    @GetMapping("/accounts/{address}/balance")
    Map<String, String> balance(HttpServletRequest http, @PathVariable String address, @RequestParam String network) {
        Caller.of(http);
        if (!address.matches("0x[0-9a-f]{40}") || !network.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new ApiException(400, "API_REQUEST_INVALID");
        }
        return Map.of("address", address, "network", network, "balanceWei", gateway.balance(address, network));
    }

    // --- Tâches et transactions ----------------------------------------------------------------

    @GetMapping("/tasks")
    List<Transactions.Task> tasks(HttpServletRequest http) {
        return transactions.tasks(Caller.of(http));
    }

    @GetMapping("/transactions")
    List<Transactions.Summary> transactions(HttpServletRequest http) {
        Caller.of(http);
        return transactions.list();
    }

    @GetMapping("/transactions/{intentHash}")
    Transactions.Detail transaction(HttpServletRequest http, @PathVariable String intentHash) {
        Caller.of(http);
        return transactions.detail(intentHash);
    }

    @PostMapping("/transactions")
    Transactions.Summary create(HttpServletRequest http, @RequestBody byte[] body) throws ProtocolException {
        Caller caller = Caller.user(http);
        byte[] intent = envelope(body, "intent");
        return audit.audited(caller.personId(), "INTENTION", null, () -> transactions.create(caller, intent));
    }

    @PostMapping("/transactions/{intentHash}/validations")
    Transactions.Summary validate(HttpServletRequest http, @PathVariable String intentHash, @RequestBody byte[] body)
            throws ProtocolException {
        Caller caller = Caller.user(http);
        byte[] validation = envelope(body, "validation");
        return audit.audited(caller.personId(), "VALIDATION", intentHash, () -> transactions.validate(caller, intentHash, validation));
    }

    @PostMapping("/transactions/{intentHash}/cancellation")
    Transactions.Summary cancel(HttpServletRequest http, @PathVariable String intentHash, @RequestBody byte[] body)
            throws ProtocolException {
        Caller caller = Caller.user(http);
        byte[] cancellation = envelope(body, "cancellation");
        return audit.audited(caller.personId(), "ANNULATION", intentHash, () -> transactions.cancel(caller, intentHash, cancellation));
    }

    @PostMapping("/transactions/{intentHash}/send-order")
    Transactions.Summary send(HttpServletRequest http, @PathVariable String intentHash, @RequestBody byte[] body)
            throws ProtocolException {
        Caller caller = Caller.user(http);
        byte[] sendOrder = envelope(body, "sendOrder");
        return audit.audited(caller.personId(), "ENVOI", intentHash, () -> transactions.send(caller, intentHash, sendOrder));
    }

    // --- Journal -------------------------------------------------------------------------------

    @GetMapping("/audit")
    List<AuditLog.Entry> audit(HttpServletRequest http, @RequestParam(defaultValue = "0") long after) {
        Caller.of(http);
        return audit.entries(after);
    }
}
