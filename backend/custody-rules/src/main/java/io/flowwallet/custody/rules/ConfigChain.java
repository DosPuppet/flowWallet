package io.flowwallet.custody.rules;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigApproval;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Person;
import io.flowwallet.custody.rules.SignedObjects.Opened;

/**
 * Chaîne des versions de configuration, vérifiée depuis l'ancre de confiance
 * (docs/PROTOCOL.md, section 7.1).
 *
 * <p>Une chaîne ne se construit que par {@link #start} et {@link #append} : toute version qu'elle
 * contient a donc passé toutes les règles. Elle est immuable ; {@code append} rend une nouvelle
 * chaîne.
 */
public final class ConfigChain {

    private static final String CONFIG = "custody.config";
    private static final String APPROVAL = "custody.config-approval";

    private final List<ConfigVersion> versions;

    private ConfigChain(List<ConfigVersion> versions) {
        this.versions = List.copyOf(versions);
    }

    /**
     * Ouvre la chaîne sur sa version initiale.
     *
     * @param anchorHash empreinte de la version initiale, inscrite à la main chez celui qui vérifie
     * @param initialEnvelope enveloppe de la version initiale
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public static ConfigChain start(String anchorHash, byte[] initialEnvelope) throws ProtocolException {
        Opened<ConfigVersion> opened = SignedObjects.open(initialEnvelope, CONFIG, ConfigVersion.class);
        ConfigVersion config = opened.object();
        if (!config.hash().equals(anchorHash)) {
            throw new ProtocolException(ErrorCode.CFG_ANCHOR_MISMATCH);
        }
        if (config.seq() != 0 || config.prev() != null) {
            throw new ProtocolException(ErrorCode.CFG_INITIAL_FORM);
        }
        // La version initiale est signée par l'un des administrateurs qu'elle déclare.
        Person author = config.admin(config.signer())
                .orElseThrow(() -> new ProtocolException(ErrorCode.CFG_AUTHOR_NOT_ADMIN, config.signer()));
        opened.verifySignatures(author.keys());
        ConfigRules.check(config);
        if (!config.accounts().isEmpty() || !config.workflows().isEmpty()) {
            // L'ancre n'engage aucun fonds : comptes et workflows passent par une approbation.
            throw new ProtocolException(ErrorCode.CFG_INITIAL_NOT_EMPTY);
        }
        return new ConfigChain(List.of(config));
    }

    /**
     * Ajoute la version suivante.
     *
     * @param configEnvelope enveloppe de la version N+1
     * @param approvalEnvelopes approbations ; chacune doit être valable, et il en faut au moins le
     *     quorum de la version N
     * @return la chaîne prolongée
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public ConfigChain append(byte[] configEnvelope, List<byte[]> approvalEnvelopes) throws ProtocolException {
        ConfigVersion next = checkNext(configEnvelope);
        Set<String> approvers = new HashSet<>();
        for (byte[] approvalEnvelope : approvalEnvelopes) {
            ConfigApproval approval = checkApproval(next, approvalEnvelope);
            if (!approvers.add(approval.signer())) {
                throw new ProtocolException(ErrorCode.CFG_APPROVAL_DUPLICATE, approval.signer());
            }
        }
        if (approvers.size() < head().adminQuorum()) {
            throw new ProtocolException(ErrorCode.CFG_QUORUM_NOT_MET);
        }

        List<ConfigVersion> extended = new ArrayList<>(versions);
        extended.add(next);
        return new ConfigChain(extended);
    }

    /**
     * Contrôle une version proposée pour suivre la version courante, sans ses approbations :
     * numéro d'ordre, version précédente, auteur, signatures, règles de publication.
     *
     * <p>Le serveur de workflows s'en sert quand un administrateur fige un brouillon : la version
     * est jugée avant d'être soumise à l'approbation des autres.
     *
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public ConfigVersion checkNext(byte[] configEnvelope) throws ProtocolException {
        ConfigVersion head = head();
        Opened<ConfigVersion> opened = SignedObjects.open(configEnvelope, CONFIG, ConfigVersion.class);
        ConfigVersion next = opened.object();
        if (next.seq() != head.seq() + 1) {
            throw new ProtocolException(ErrorCode.CFG_SEQ);
        }
        if (!head.hash().equals(next.prev())) {
            throw new ProtocolException(ErrorCode.CFG_PREV_MISMATCH);
        }
        // L'autorité vient de la version N : c'est elle qui dit qui est administrateur.
        Person author = head.admin(next.signer())
                .orElseThrow(() -> new ProtocolException(ErrorCode.CFG_AUTHOR_NOT_ADMIN, next.signer()));
        opened.verifySignatures(author.keys());
        ConfigRules.check(next);
        return next;
    }

    /**
     * Contrôle une approbation d'une version proposée : elle cite la version et son numéro, et
     * elle est signée par un administrateur de la version courante.
     *
     * <p>Ne dit pas si cet administrateur a déjà approuvé : c'est à l'appelant de ne compter
     * chaque administrateur qu'une fois.
     *
     * @param next version rendue par {@link #checkNext}
     * @throws ProtocolException avec le code de la première règle enfreinte
     */
    public ConfigApproval checkApproval(ConfigVersion next, byte[] approvalEnvelope) throws ProtocolException {
        Opened<ConfigApproval> approval = SignedObjects.open(approvalEnvelope, APPROVAL, ConfigApproval.class);
        if (!approval.object().config().equals(next.hash())) {
            throw new ProtocolException(ErrorCode.CFG_APPROVAL_WRONG_CONFIG);
        }
        if (approval.object().seq() != next.seq()) {
            throw new ProtocolException(ErrorCode.CFG_APPROVAL_WRONG_SEQ);
        }
        Person approver = head().admin(approval.object().signer()).orElseThrow(
                () -> new ProtocolException(ErrorCode.CFG_APPROVAL_NOT_ADMIN, approval.object().signer()));
        approval.verifySignatures(approver.keys());
        return approval.object();
    }

    /** La version courante : la dernière de la chaîne. */
    public ConfigVersion head() {
        return versions.getLast();
    }

    /** La version qui a cette empreinte, si elle est dans la chaîne. */
    public Optional<ConfigVersion> find(String hash) {
        return versions.stream().filter(version -> version.hash().equals(hash)).findFirst();
    }

    /** Toutes les versions, de l'initiale à la courante. */
    public List<ConfigVersion> versions() {
        return versions;
    }
}
