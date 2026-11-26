package io.flowwallet.workflow;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.Cancellation;
import io.flowwallet.custody.protocol.objects.Intent;
import io.flowwallet.custody.protocol.objects.ObjectReader;
import io.flowwallet.custody.protocol.objects.Validation;
import io.flowwallet.custody.rules.ConfigChain;
import io.flowwallet.custody.rules.TransactionRules;
import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.custody.rules.TransactionRules.IntentContext;
import io.flowwallet.custody.rules.TransactionRules.Progress;
import io.flowwallet.custody.rules.TransactionRules.VerifiedDossier;
import io.flowwallet.support.ApiException;
import io.flowwallet.workflow.Gateway.ExecutionStatus;

/**
 * Cycle de vie d'une transaction.
 *
 * <p>Le serveur reçoit les objets signés par les navigateurs, leur applique les mêmes règles que
 * la passerelle ({@code custody-rules}), les garde tels quels et en déduit l'état de la
 * transaction. Il ne signe rien et ne peut rien fabriquer : quand l'ordre d'envoi arrive, il
 * remet à la passerelle le dossier complet, qu'elle revérifie entièrement.
 *
 * <p>Les méthodes qui changent une transaction s'excluent l'une l'autre : le serveur de workflows
 * tourne en un seul exemplaire.
 */
@Component
class Transactions {

    private static final Logger LOG = LoggerFactory.getLogger(Transactions.class);

    /** États d'une transaction (PLAN-PROTOTYPE.md, « Règles de workflow »). */
    enum State {
        /** En attente de validation (étape i/n). */
        AWAITING_VALIDATION,
        /** Validée, prête à envoyer. */
        READY_TO_SEND,
        /** Envoi en cours : la passerelle a accepté le dossier. */
        SENDING,
        /** Envoyée : la transaction est diffusée. */
        SENT,
        /** Confirmée : la transaction est minée. */
        CONFIRMED,
        /** Échec : refus définitif de la passerelle, ou transaction minée en échec. */
        FAILED,
        /** Rejetée par un valideur. */
        REJECTED,
        /** Annulée par son créateur. */
        CANCELLED,
        /** Expirée. */
        EXPIRED;

        boolean isOpen() {
            return this == AWAITING_VALIDATION || this == READY_TO_SEND;
        }
    }

    /** Ce que la liste des transactions montre. */
    record Summary(
            String intentHash, String state, int step, int steps, String creator, String account, String network,
            String to, String amountWei, long iat, long exp, String failureCode, String txHash) {
    }

    /** Une transaction avec tous ses objets signés, pour que le navigateur les vérifie et les affiche. */
    record Detail(Summary summary, String intent, List<String> validations, String cancellation, String sendOrder) {
    }

    /** Une chose à faire pour la personne connectée. */
    record Task(String kind, String intentHash, Integer step, Long draftId) {
    }

    private record Row(String intentHash, byte[] envelope, State state, String failureCode, String txHash) {
    }

    private final JdbcClient jdbc;
    private final ChainStore chains;
    private final Gateway gateway;
    private final Drafts drafts;
    private final Clock clock;

    Transactions(JdbcClient jdbc, ChainStore chains, Gateway gateway, Drafts drafts, Clock clock) {
        this.jdbc = jdbc;
        this.chains = chains;
        this.gateway = gateway;
        this.drafts = drafts;
        this.clock = clock;
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    // --- Création ------------------------------------------------------------------------------

    /** Reçoit une intention signée par son créateur. */
    synchronized Summary create(Caller caller, byte[] intentEnvelope) throws ProtocolException {
        IntentContext context = TransactionRules.admitIntent(chains.requireChain(), intentEnvelope, now());
        Intent intent = context.intent();
        caller.mustBe(intent.signer());
        Timestamp at = Timestamp.from(clock.instant());
        try {
            jdbc.sql("insert into tx (intent_hash, envelope, state, creator, exp, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)")
                    .params(intent.hash(), intentEnvelope, State.AWAITING_VALIDATION.name(), intent.signer(), intent.exp(), at, at)
                    .update();
        } catch (DuplicateKeyException e) {
            throw ApiCodes.transactionExists();
        }
        return summary(load(intent.hash()));
    }

    // --- Validation, rejet ---------------------------------------------------------------------

    /** Reçoit la validation ou le rejet d'un valideur sur l'étape en cours. */
    synchronized Summary validate(Caller caller, String intentHash, byte[] validationEnvelope) throws ProtocolException {
        Row row = open(intentHash, State.AWAITING_VALIDATION);
        IntentContext context = context(row);
        List<Validation> accepted = accepted(intentHash);
        Validation validation;
        try {
            validation = TransactionRules.admitValidation(context, accepted, validationEnvelope, now());
        } catch (ProtocolException e) {
            closeIfDead(intentHash, e.code().name());
            throw e;
        }
        caller.mustBe(validation.signer());
        jdbc.sql("insert into tx_validation (hash, intent_hash, envelope) values (?, ?, ?)")
                .params(validation.hash(), intentHash, validationEnvelope)
                .update();

        accepted.add(validation);
        Progress progress = TransactionRules.progress(context, accepted, now());
        switch (progress.state()) {
            case REJECTED -> setState(intentHash, State.REJECTED, null, null);
            case READY_TO_SEND -> setState(intentHash, State.READY_TO_SEND, null, null);
            default -> { }
        }
        return summary(load(intentHash));
    }

    // --- Annulation ----------------------------------------------------------------------------

    /** Reçoit l'annulation signée par le créateur, tant que l'envoi n'a pas commencé. */
    synchronized Summary cancel(Caller caller, String intentHash, byte[] cancellationEnvelope) throws ProtocolException {
        Row row = open(intentHash, State.AWAITING_VALIDATION, State.READY_TO_SEND);
        Cancellation cancellation = TransactionRules.admitCancellation(context(row), cancellationEnvelope);
        caller.mustBe(cancellation.signer());
        storeObject(intentHash, "cancellation", cancellationEnvelope);
        setState(intentHash, State.CANCELLED, null, null);
        return summary(load(intentHash));
    }

    // --- Envoi ---------------------------------------------------------------------------------

    /**
     * Reçoit l'ordre d'envoi et remet le dossier complet à la passerelle.
     *
     * <p>Si la passerelle refuse pour une raison passagère (compte occupé, frais au-dessus du
     * plafond, nœud injoignable), la transaction reste prête à envoyer : le même ordre pourra
     * être représenté.
     */
    synchronized Summary send(Caller caller, String intentHash, byte[] sendOrderEnvelope) throws ProtocolException {
        Row row = open(intentHash, State.READY_TO_SEND);
        Dossier dossier = new Dossier(row.envelope(), validationEnvelopes(intentHash), sendOrderEnvelope);
        ExecutionStatus status;
        try {
            // Le serveur applique d'abord lui-même les règles : il refuse tôt ce que la passerelle refuserait.
            VerifiedDossier verified = TransactionRules.verifyDossier(chains.requireChain(), dossier, now());
            caller.mustBe(verified.sendOrder().signer());
            status = gateway.submit(dossier);
        } catch (ProtocolException e) {
            closeIfDead(intentHash, e.code().name());
            throw e;
        } catch (ApiException e) {
            closeIfDead(intentHash, e.code());
            throw e;
        }
        storeObject(intentHash, "send-order", sendOrderEnvelope);
        apply(intentHash, status);
        return summary(load(intentHash));
    }

    /** Traduit l'état d'une exécution de la passerelle en état de la transaction. */
    private void apply(String intentHash, ExecutionStatus status) {
        switch (status.state()) {
            case "RESERVED", "SIGNED" -> setState(intentHash, State.SENDING, null, status.txHash());
            case "BROADCAST" -> setState(intentHash, State.SENT, null, status.txHash());
            case "CONFIRMED" -> setState(intentHash, State.CONFIRMED, null, status.confirmedTxHash());
            default -> setState(intentHash, State.FAILED, status.code(), status.txHash());
        }
    }

    /**
     * Ferme une transaction qu'un refus rend définitivement inexécutable : la configuration a
     * changé depuis sa création, ou elle est expirée. Tout autre refus la laisse en l'état.
     */
    private void closeIfDead(String intentHash, String code) {
        if (code.startsWith("TX_CONFIG_CHANGED")) {
            setState(intentHash, State.FAILED, code, null);
        } else if (code.equals(ErrorCode.TX_INTENT_EXPIRED.name())) {
            setState(intentHash, State.EXPIRED, null, null);
        }
    }

    // --- Suivi ---------------------------------------------------------------------------------

    /** Constate les expirations et suit auprès de la passerelle les transactions en cours d'envoi. */
    synchronized void track() {
        jdbc.sql("update tx set state = 'EXPIRED', updated_at = ? where state in ('AWAITING_VALIDATION', 'READY_TO_SEND') and exp <= ?")
                .params(Timestamp.from(clock.instant()), now())
                .update();
        for (String intentHash : jdbc.sql("select intent_hash from tx where state in ('SENDING', 'SENT')").query(String.class).list()) {
            try {
                apply(intentHash, gateway.execution(intentHash));
            } catch (ApiException e) {
                LOG.warn("suivi de la transaction {} impossible pour l'instant : {}", intentHash, e.code());
            }
        }
    }

    // --- Lecture -------------------------------------------------------------------------------

    List<Summary> list() {
        track();
        return jdbc.sql("select intent_hash from tx order by created_at desc limit 500").query(String.class).list().stream()
                .map(intentHash -> summary(load(intentHash)))
                .toList();
    }

    Detail detail(String intentHash) {
        track();
        Row row = load(intentHash);
        return new Detail(
                summary(row),
                Base64Url.encode(row.envelope()),
                validationEnvelopes(intentHash).stream().map(Base64Url::encode).toList(),
                object(intentHash, "cancellation").map(Base64Url::encode).orElse(null),
                object(intentHash, "send-order").map(Base64Url::encode).orElse(null));
    }

    /** Ce que la personne connectée a à faire. */
    List<Task> tasks(Caller caller) {
        track();
        List<Task> tasks = new ArrayList<>();
        if (caller.role() == Caller.Role.ADMIN) {
            drafts.awaitingApprovalBy(caller.personId()).forEach(id -> tasks.add(new Task("APPROVE", null, null, id)));
            return tasks;
        }
        for (String intentHash : jdbc.sql("select intent_hash from tx where state in ('AWAITING_VALIDATION', 'READY_TO_SEND') order by created_at")
                .query(String.class).list()) {
            Row row = load(intentHash);
            IntentContext context;
            try {
                context = context(row);
            } catch (ProtocolException | ApiException e) {
                continue;
            }
            List<Validation> accepted = accepted(intentHash);
            Set<String> actors = new HashSet<>();
            actors.add(context.creator().id());
            accepted.forEach(validation -> actors.add(validation.signer()));
            if (actors.contains(caller.personId())) {
                // Une personne n'agit qu'une fois par transaction.
                continue;
            }
            if (row.state() == State.AWAITING_VALIDATION) {
                int step = TransactionRules.progress(context, accepted, now()).step();
                String group = context.workflow().steps().get(step - 1).group();
                if (isMember(context, group, caller.personId())) {
                    tasks.add(new Task("VALIDATE", intentHash, step, null));
                }
            } else if (isMember(context, context.workflow().senderGroup(), caller.personId())) {
                tasks.add(new Task("SEND", intentHash, null, null));
            }
        }
        return tasks;
    }

    private static boolean isMember(IntentContext context, String groupId, String personId) {
        return context.config().group(groupId).map(group -> group.members().contains(personId)).orElse(false);
    }

    private Summary summary(Row row) {
        try {
            IntentContext context = context(row);
            Intent intent = context.intent();
            int steps = context.workflow().steps().size();
            int step = TransactionRules.progress(context, accepted(row.intentHash()), now()).step();
            return new Summary(
                    row.intentHash(), row.state().name(), step, steps, intent.signer(), intent.account(),
                    intent.params().network(), intent.params().to(), intent.params().amountWei().toString(),
                    intent.header().iat(), intent.exp(), row.failureCode(), row.txHash());
        } catch (ProtocolException e) {
            // L'intention enregistrée ne se relit plus : la base a été altérée.
            return new Summary(row.intentHash(), State.FAILED.name(), 0, 0, null, null, null, null, null, 0, 0, e.code().name(), null);
        }
    }

    // --- Accès aux données ---------------------------------------------------------------------

    private IntentContext context(Row row) throws ProtocolException {
        ConfigChain chain = chains.requireChain();
        return TransactionRules.openIntent(chain, row.envelope());
    }

    private Row load(String intentHash) {
        return jdbc.sql("select intent_hash, envelope, state, failure_code, tx_hash from tx where intent_hash = ?")
                .param(intentHash)
                .query((row, n) -> new Row(
                        row.getString("intent_hash"),
                        row.getBytes("envelope"),
                        State.valueOf(row.getString("state")),
                        row.getString("failure_code"),
                        row.getString("tx_hash")))
                .optional()
                .orElseThrow(ApiCodes::transactionUnknown);
    }

    /** La transaction, qui doit être dans l'un des états donnés ; l'expiration est constatée d'abord. */
    private Row open(String intentHash, State... allowed) {
        track();
        Row row = load(intentHash);
        if (!List.of(allowed).contains(row.state())) {
            throw ApiCodes.transactionState();
        }
        return row;
    }

    private void setState(String intentHash, State state, String failureCode, String txHash) {
        jdbc.sql("update tx set state = ?, failure_code = ?, tx_hash = coalesce(?, tx_hash), updated_at = ? where intent_hash = ?")
                .params(state.name(), failureCode, txHash, Timestamp.from(clock.instant()), intentHash)
                .update();
    }

    private List<byte[]> validationEnvelopes(String intentHash) {
        return jdbc.sql("select envelope from tx_validation where intent_hash = ? order by position")
                .param(intentHash)
                .query((row, n) -> row.getBytes(1))
                .list();
    }

    /** Validations déjà admises, relues de la base. */
    private List<Validation> accepted(String intentHash) {
        List<Validation> accepted = new ArrayList<>();
        for (byte[] envelope : validationEnvelopes(intentHash)) {
            try {
                accepted.add(ObjectReader.read(EnvelopeCodec.parse(envelope), Validation.class));
            } catch (ProtocolException e) {
                throw new IllegalStateException("validation enregistrée illisible pour " + intentHash, e);
            }
        }
        return accepted;
    }

    private void storeObject(String intentHash, String kind, byte[] envelope) {
        jdbc.sql("""
                        insert into tx_object (intent_hash, kind, envelope) values (?, ?, ?)
                        on conflict (intent_hash, kind) do update set envelope = excluded.envelope""")
                .params(intentHash, kind, envelope)
                .update();
    }

    private Optional<byte[]> object(String intentHash, String kind) {
        return jdbc.sql("select envelope from tx_object where intent_hash = ? and kind = ?")
                .params(intentHash, kind)
                .query((row, n) -> row.getBytes(1))
                .optional();
    }
}
