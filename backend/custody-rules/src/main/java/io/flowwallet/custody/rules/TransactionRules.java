package io.flowwallet.custody.rules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.Cancellation;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Account;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Group;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Network;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Person;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Step;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Workflow;
import io.flowwallet.custody.protocol.objects.Intent;
import io.flowwallet.custody.protocol.objects.SendOrder;
import io.flowwallet.custody.protocol.objects.Validation;
import io.flowwallet.custody.protocol.objects.Validation.Decision;
import io.flowwallet.custody.rules.SignedObjects.Opened;

/**
 * Règles d'une transaction (docs/PROTOCOL.md, section 7.2).
 *
 * <p>Deux usages des mêmes règles :
 *
 * <ul>
 *   <li>le serveur de workflows fait avancer une transaction objet par objet :
 *       {@link #admitIntent}, {@link #admitValidation}, {@link #admitCancellation},
 *       {@link #progress} ;
 *   <li>la passerelle revérifie d'un bloc le dossier complet avant de faire signer :
 *       {@link #verifyDossier}. Elle ne s'appuie sur rien de ce que le serveur a conclu.
 * </ul>
 *
 * <p>Une transaction est jugée selon la version de configuration que cite son intention, et
 * n'avance que si ce qui la concerne est resté identique dans la version courante.
 */
public final class TransactionRules {

    /** Avance tolérée de l'horloge du navigateur sur celle du serveur, en secondes. */
    public static final long CLOCK_SKEW_SECONDS = 300;

    private static final String INTENT = "custody.intent";
    private static final String VALIDATION = "custody.validation";
    private static final String SEND_ORDER = "custody.send-order";
    private static final String CANCELLATION = "custody.cancellation";

    private TransactionRules() {
    }

    /**
     * Une intention admise, avec ce que la version citée dit d'elle.
     *
     * @param chain chaîne de configuration dans laquelle l'intention a été jugée
     * @param config version citée par l'intention
     * @param creator créateur, tel qu'inscrit dans la version citée
     */
    public record IntentContext(
            ConfigChain chain, ConfigVersion config, Intent intent, Person creator, Account account, Network network, Workflow workflow) {

        /** Groupe d'une étape (numérotée à partir de 1), dans la version citée. */
        Group stepGroup(int step) {
            return config.group(workflow.steps().get(step - 1).group()).orElseThrow();
        }
    }

    /** État d'avancement d'une transaction. */
    public enum State {
        /** Une étape attend encore des validations. */
        AWAITING_VALIDATION,
        /** Toutes les étapes ont leur quorum : l'ordre d'envoi peut être donné. */
        READY_TO_SEND,
        /** Un rejet signé a arrêté la transaction. */
        REJECTED,
        /** L'intention est expirée. */
        EXPIRED
    }

    /**
     * Avancement d'une transaction.
     *
     * @param state état
     * @param step étape en cours ou étape du rejet (à partir de 1) ; nombre d'étapes si tout est validé
     * @param approvals validations retenues, étape par étape
     */
    public record Progress(State state, int step, List<List<Validation>> approvals) {
    }

    /**
     * Dossier d'autorisation, tel que le serveur de workflows le transmet à la passerelle.
     *
     * @param intent enveloppe de l'intention
     * @param validations enveloppes des validations, toutes étapes confondues
     * @param sendOrder enveloppe de l'ordre d'envoi
     */
    public record Dossier(byte[] intent, List<byte[]> validations, byte[] sendOrder) {
    }

    /**
     * Dossier vérifié : ce dont la passerelle a besoin pour construire la transaction.
     *
     * @param context l'intention et la version qu'elle cite
     * @param validations validations retenues, étape par étape
     * @param currentAccount le compte dans la version courante (identique à celui de la version citée)
     * @param currentNetwork le réseau dans la version courante : ce sont ses plafonds de frais qui s'appliquent
     */
    public record VerifiedDossier(
            IntentContext context, List<List<Validation>> validations, SendOrder sendOrder, Account currentAccount, Network currentNetwork) {
    }

    // --- Intention ---------------------------------------------------------------------------

    /**
     * Admet une intention à sa création.
     *
     * @param now instant courant, en secondes depuis le 1er janvier 1970
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public static IntentContext admitIntent(ConfigChain chain, byte[] intentEnvelope, long now) throws ProtocolException {
        IntentContext context = openIntent(chain, intentEnvelope);
        checkIntentTime(context, now);
        checkUnchanged(context, List.of(context.creator()));
        return context;
    }

    /**
     * Relit une intention déjà admise, face à la chaîne telle qu'elle est aujourd'hui.
     *
     * <p>Contrôles 2 à 4 de la passerelle, hors horloge : tout ce qui se juge sur l'intention et
     * la version qu'elle cite. Le serveur de workflows s'en sert pour retrouver le contexte d'une
     * transaction en cours avant d'admettre une validation ou une annulation.
     */
    public static IntentContext openIntent(ConfigChain chain, byte[] intentEnvelope) throws ProtocolException {
        Opened<Intent> opened = SignedObjects.open(intentEnvelope, INTENT, Intent.class);
        Intent intent = opened.object();
        ConfigVersion config = chain.find(intent.config())
                .orElseThrow(() -> new ProtocolException(ErrorCode.TX_CONFIG_UNKNOWN));
        Person creator = user(config, intent.signer());
        opened.verifySignatures(creator.keys());

        Account account = config.account(intent.account())
                .orElseThrow(() -> new ProtocolException(ErrorCode.TX_ACCOUNT_UNKNOWN, intent.account()));
        Workflow workflow = config.workflow(account.id(), intent.kind())
                .orElseThrow(() -> new ProtocolException(ErrorCode.TX_NO_WORKFLOW, account.id()));
        if (!account.network().equals(intent.params().network())) {
            throw new ProtocolException(ErrorCode.TX_NETWORK_MISMATCH);
        }
        if (!isMember(config, workflow.initiatorGroup(), creator.id())) {
            throw new ProtocolException(ErrorCode.TX_CREATOR_NOT_INITIATOR, creator.id());
        }
        if (!account.active()) {
            throw new ProtocolException(ErrorCode.TX_ACCOUNT_INACTIVE, account.id());
        }
        Network network = config.network(account.network()).orElseThrow();
        return new IntentContext(chain, config, intent, creator, account, network, workflow);
    }

    /** Règles d'horloge de l'intention : date de création crédible, durée de vie bornée, non expirée. */
    private static void checkIntentTime(IntentContext context, long now) throws ProtocolException {
        Intent intent = context.intent();
        // Une intention datée dans le futur repousserait d'autant son expiration : la durée de vie
        // maximale ne borne quelque chose que si la date de création est crédible.
        if (intent.header().iat() > now + CLOCK_SKEW_SECONDS) {
            throw new ProtocolException(ErrorCode.TX_INTENT_NOT_YET_VALID);
        }
        long lifetime = intent.exp() - intent.header().iat();
        if (lifetime <= 0 || lifetime > context.config().maxIntentLifetime()) {
            throw new ProtocolException(ErrorCode.TX_INTENT_LIFETIME);
        }
        if (now >= intent.exp()) {
            throw new ProtocolException(ErrorCode.TX_INTENT_EXPIRED);
        }
    }

    // --- Validations, une par une (serveur de workflows) ---------------------------------------

    /**
     * Admet une validation ou un rejet sur l'étape en cours.
     *
     * @param accepted validations déjà admises pour cette transaction, dans l'ordre d'arrivée
     * @param validationEnvelope enveloppe de la validation candidate
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public static Validation admitValidation(IntentContext context, List<Validation> accepted, byte[] validationEnvelope, long now)
            throws ProtocolException {
        if (now >= context.intent().exp()) {
            throw new ProtocolException(ErrorCode.TX_INTENT_EXPIRED);
        }
        Progress progress = progress(context, accepted, now);
        if (progress.state() == State.REJECTED) {
            throw new ProtocolException(ErrorCode.TX_REJECTED);
        }
        if (progress.state() == State.READY_TO_SEND) {
            throw new ProtocolException(ErrorCode.TX_ALREADY_VALIDATED);
        }

        Opened<Validation> opened = SignedObjects.open(validationEnvelope, VALIDATION, Validation.class);
        Validation validation = opened.object();
        Person validator = checkValidation(context, opened);
        if (validation.step() != progress.step()) {
            throw new ProtocolException(ErrorCode.TX_STEP_NOT_CURRENT);
        }
        if (accepted.stream().anyMatch(other -> other.hash().equals(validation.hash()))) {
            throw new ProtocolException(ErrorCode.TX_VALIDATION_DUPLICATE);
        }

        // Une personne, et une clé, n'agit qu'une fois par transaction.
        List<Person> actors = new ArrayList<>();
        actors.add(context.creator());
        for (Validation other : accepted) {
            actors.add(user(context.config(), other.signer()));
        }
        actors.add(validator);
        checkDistinct(context, actors, false);

        if (!validation.prev().equals(hashes(previousStep(progress, validation.step())))) {
            throw new ProtocolException(ErrorCode.TX_STEP_ORDER);
        }
        checkUnchanged(context, List.of(validator));
        return validation;
    }

    /**
     * Contrôles propres à une validation, communs aux deux usages : elle cite l'intention, porte
     * sur une étape qui existe, est signée par un utilisateur membre du groupe de l'étape.
     */
    private static Person checkValidation(IntentContext context, Opened<Validation> opened) throws ProtocolException {
        Validation validation = opened.object();
        if (!validation.intent().equals(context.intent().hash())) {
            throw new ProtocolException(ErrorCode.TX_VALIDATION_WRONG_INTENT);
        }
        if (validation.step() > context.workflow().steps().size()) {
            throw new ProtocolException(ErrorCode.TX_STEP_UNKNOWN);
        }
        Person validator = user(context.config(), validation.signer());
        opened.verifySignatures(validator.keys());
        if (!context.stepGroup(validation.step()).members().contains(validator.id())) {
            throw new ProtocolException(ErrorCode.TX_VALIDATOR_NOT_IN_GROUP, validator.id());
        }
        return validator;
    }

    /**
     * Avancement d'une transaction à partir des validations déjà admises.
     *
     * <p>Les validations fournies doivent toutes venir de {@link #admitValidation} : cette
     * méthode les compte, elle ne les revérifie pas.
     */
    public static Progress progress(IntentContext context, List<Validation> accepted, long now) {
        List<Step> steps = context.workflow().steps();
        List<List<Validation>> approvals = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            approvals.add(new ArrayList<>());
        }
        for (Validation validation : accepted) {
            if (validation.decision() == Decision.REJECT) {
                return new Progress(State.REJECTED, validation.step(), approvals);
            }
            approvals.get(validation.step() - 1).add(validation);
        }
        int current = 1;
        while (current <= steps.size() && approvals.get(current - 1).size() >= steps.get(current - 1).quorum()) {
            current++;
        }
        boolean complete = current > steps.size();
        State state = complete ? State.READY_TO_SEND : State.AWAITING_VALIDATION;
        if (now >= context.intent().exp()) {
            state = State.EXPIRED;
        }
        return new Progress(state, complete ? steps.size() : current, approvals);
    }

    // --- Annulation ----------------------------------------------------------------------------

    /**
     * Admet l'annulation d'une transaction par son créateur.
     *
     * <p>Les règles ne disent pas si l'annulation arrive à temps : c'est le serveur de workflows
     * qui sait si l'envoi a déjà commencé.
     */
    public static Cancellation admitCancellation(IntentContext context, byte[] cancellationEnvelope) throws ProtocolException {
        Opened<Cancellation> opened = SignedObjects.open(cancellationEnvelope, CANCELLATION, Cancellation.class);
        if (!opened.object().intent().equals(context.intent().hash())) {
            throw new ProtocolException(ErrorCode.TX_CANCEL_WRONG_INTENT);
        }
        if (!opened.object().signer().equals(context.creator().id())) {
            throw new ProtocolException(ErrorCode.TX_CANCEL_NOT_CREATOR, opened.object().signer());
        }
        opened.verifySignatures(context.creator().keys());
        return opened.object();
    }

    // --- Dossier complet (passerelle) ----------------------------------------------------------

    /**
     * Vérifie un dossier d'autorisation complet : contrôles 2 à 8 de la passerelle.
     *
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public static VerifiedDossier verifyDossier(ConfigChain chain, Dossier dossier, long now) throws ProtocolException {
        // Contrôles 2 à 4 : l'intention.
        IntentContext context = openIntent(chain, dossier.intent());
        checkIntentTime(context, now);
        List<Step> steps = context.workflow().steps();

        // Contrôle 5 : les validations, étape par étape.
        List<List<Validation>> byStep = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            byStep.add(new ArrayList<>());
        }
        Map<String, Person> signerOfValidation = new LinkedHashMap<>();
        for (byte[] validationEnvelope : dossier.validations()) {
            Opened<Validation> opened = SignedObjects.open(validationEnvelope, VALIDATION, Validation.class);
            Validation validation = opened.object();
            Person validator = checkValidation(context, opened);
            if (signerOfValidation.putIfAbsent(validation.hash(), validator) != null) {
                throw new ProtocolException(ErrorCode.TX_VALIDATION_DUPLICATE);
            }
            if (validation.decision() == Decision.REJECT) {
                throw new ProtocolException(ErrorCode.TX_REJECTED);
            }
            byStep.get(validation.step() - 1).add(validation);
        }
        for (int step = 1; step <= steps.size(); step++) {
            List<Validation> validations = byStep.get(step - 1);
            int quorum = steps.get(step - 1).quorum();
            if (validations.size() < quorum) {
                throw new ProtocolException(ErrorCode.TX_QUORUM_NOT_MET, "étape " + step);
            }
            if (validations.size() > quorum) {
                // Exactement le quorum : une validation de trop n'a été demandée par personne.
                throw new ProtocolException(ErrorCode.TX_QUORUM_EXCEEDED, "étape " + step);
            }
            List<String> previous = step == 1 ? List.of() : hashes(byStep.get(step - 2));
            for (Validation validation : validations) {
                if (!validation.prev().equals(previous)) {
                    throw new ProtocolException(ErrorCode.TX_STEP_ORDER, "étape " + step);
                }
            }
        }

        // Contrôle 6 : l'ordre d'envoi.
        Opened<SendOrder> openedOrder = SignedObjects.open(dossier.sendOrder(), SEND_ORDER, SendOrder.class);
        SendOrder sendOrder = openedOrder.object();
        if (!sendOrder.intent().equals(context.intent().hash())) {
            throw new ProtocolException(ErrorCode.TX_SEND_ORDER_WRONG_INTENT);
        }
        if (!sendOrder.validations().equals(hashes(byStep.getLast()))) {
            throw new ProtocolException(ErrorCode.TX_SEND_ORDER_WRONG_VALIDATIONS);
        }
        Person sender = user(context.config(), sendOrder.signer());
        openedOrder.verifySignatures(sender.keys());
        if (!isMember(context.config(), context.workflow().senderGroup(), sender.id())) {
            throw new ProtocolException(ErrorCode.TX_SENDER_NOT_IN_GROUP, sender.id());
        }
        if (now >= sendOrder.exp()) {
            throw new ProtocolException(ErrorCode.TX_SEND_ORDER_EXPIRED);
        }

        // Contrôle 7 : créateur, valideurs et expéditeur tous distincts.
        List<Person> actors = new ArrayList<>();
        actors.add(context.creator());
        for (List<Validation> validations : byStep) {
            for (Validation validation : validations) {
                actors.add(signerOfValidation.get(validation.hash()));
            }
        }
        actors.add(sender);
        checkDistinct(context, actors, true);

        // Contrôle 8 : rien de ce qui concerne la transaction n'a changé depuis.
        checkUnchanged(context, actors);
        ConfigVersion head = chain.head();
        Account currentAccount = head.account(context.account().id()).orElseThrow();
        Network currentNetwork = head.network(currentAccount.network()).orElseThrow();
        return new VerifiedDossier(context, byStep, sendOrder, currentAccount, currentNetwork);
    }

    // --- Règles communes -----------------------------------------------------------------------

    private static Person user(ConfigVersion config, String id) throws ProtocolException {
        // Un administrateur n'est pas un utilisateur : il ne crée, ne valide ni n'envoie.
        return config.user(id).orElseThrow(() -> new ProtocolException(ErrorCode.TX_SIGNER_UNKNOWN, id));
    }

    private static boolean isMember(ConfigVersion config, String groupId, String personId) {
        return config.group(groupId).map(group -> group.members().contains(personId)).orElse(false);
    }

    private static List<String> hashes(List<Validation> validations) {
        return validations.stream().map(Validation::hash).sorted().toList();
    }

    private static List<Validation> previousStep(Progress progress, int step) {
        return step == 1 ? List.of() : progress.approvals().get(step - 2);
    }

    /**
     * Créateur, valideurs et expéditeur sont tous distincts, par personne et par clé.
     *
     * @param actors le créateur d'abord, puis les valideurs, puis l'expéditeur s'il y en a un
     * @param lastIsSender vrai si le dernier acteur est l'expéditeur
     */
    static void checkDistinct(IntentContext context, List<Person> actors, boolean lastIsSender) throws ProtocolException {
        String creator = context.creator().id();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < actors.size(); i++) {
            String id = actors.get(i).id();
            boolean isSender = lastIsSender && i == actors.size() - 1;
            if (i > 0 && id.equals(creator)) {
                throw new ProtocolException(isSender ? ErrorCode.TX_CREATOR_SENDS : ErrorCode.TX_CREATOR_VALIDATES, id);
            }
            if (!seen.add(id)) {
                throw new ProtocolException(ErrorCode.TX_PERSON_REPEATED, id);
            }
        }
        // Deux personnes distinctes ne partagent aucune clé : les règles de publication
        // l'interdisent déjà, on ne s'y fie pas.
        Map<String, String> ownerOfKey = new HashMap<>();
        for (Person actor : actors) {
            for (KeyEntry key : actor.keys()) {
                String other = ownerOfKey.putIfAbsent(key.pub(), actor.id());
                if (other != null && !other.equals(actor.id())) {
                    throw new ProtocolException(ErrorCode.TX_KEY_REPEATED, other + " et " + actor.id());
                }
            }
        }
    }

    /**
     * Contrôle 8 : le compte, son réseau, le workflow, les groupes concernés et les clés des
     * signataires sont les mêmes dans la version courante que dans la version citée.
     *
     * <p>Les libellés ({@code name}) ne comptent pas : renommer un groupe ne fait pas tomber les
     * transactions en cours.
     */
    static void checkUnchanged(IntentContext context, List<Person> signers) throws ProtocolException {
        ConfigVersion cited = context.config();
        ConfigVersion head = context.chain().head();
        if (cited.hash().equals(head.hash())) {
            return;
        }

        Account before = context.account();
        Account after = head.account(before.id()).orElse(null);
        if (after == null
                || !after.network().equals(before.network())
                || !after.address().equals(before.address())
                || !after.keyRef().equals(before.keyRef())
                || after.active() != before.active()) {
            throw new ProtocolException(ErrorCode.TX_CONFIG_CHANGED_ACCOUNT, before.id());
        }

        // Les plafonds de frais peuvent changer (ceux de la version courante s'appliquent) ;
        // l'identifiant du réseau, lui, dit sur quelle chaîne part la transaction.
        Network networkAfter = head.network(before.network()).orElse(null);
        if (networkAfter == null || networkAfter.chainId() != context.network().chainId()) {
            throw new ProtocolException(ErrorCode.TX_CONFIG_CHANGED_NETWORK, before.network());
        }

        Workflow workflow = context.workflow();
        Workflow workflowAfter = head.workflow(before.id(), workflow.intentKind()).orElse(null);
        if (workflowAfter == null
                || !workflowAfter.id().equals(workflow.id())
                || !workflowAfter.initiatorGroup().equals(workflow.initiatorGroup())
                || !workflowAfter.steps().equals(workflow.steps())
                || !workflowAfter.senderGroup().equals(workflow.senderGroup())) {
            throw new ProtocolException(ErrorCode.TX_CONFIG_CHANGED_WORKFLOW, workflow.id());
        }

        // Les signataires d'abord : le retrait d'une personne modifie aussi ses groupes, et c'est
        // le retrait qu'il faut nommer.
        for (Person signer : signers) {
            Person signerAfter = head.user(signer.id())
                    .orElseThrow(() -> new ProtocolException(ErrorCode.TX_CONFIG_CHANGED_USER, signer.id()));
            if (!new HashSet<>(signerAfter.keys()).equals(new HashSet<>(signer.keys()))) {
                throw new ProtocolException(ErrorCode.TX_CONFIG_CHANGED_KEY, signer.id());
            }
        }

        Set<String> groups = new HashSet<>();
        groups.add(workflow.initiatorGroup());
        workflow.steps().forEach(step -> groups.add(step.group()));
        groups.add(workflow.senderGroup());
        for (String groupId : groups) {
            Set<String> membersBefore = new HashSet<>(cited.group(groupId).orElseThrow().members());
            Set<String> membersAfter = head.group(groupId).map(group -> new HashSet<>(group.members())).orElse(null);
            if (!membersBefore.equals(membersAfter)) {
                throw new ProtocolException(ErrorCode.TX_CONFIG_CHANGED_GROUP, groupId);
            }
        }
    }
}
