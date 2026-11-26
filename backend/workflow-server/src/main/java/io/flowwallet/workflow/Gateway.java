package io.flowwallet.workflow;

import java.util.List;

import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.support.ApiException;

/**
 * Ce que le serveur de workflows attend de la passerelle de signature.
 *
 * <p>Il lui présente des objets signés par les navigateurs et lit ce qu'elle en a fait. Rien ici
 * ne permet de fabriquer une autorisation ni d'atteindre le HSM.
 *
 * <p>Toute méthode lève une {@link ApiException} : avec le statut et le code rendus par la
 * passerelle si elle refuse, ou {@code API_GATEWAY_UNAVAILABLE} si elle ne répond pas.
 */
interface Gateway {

    /**
     * Où en est une exécution, vue par la passerelle.
     *
     * @param state {@code RESERVED}, {@code SIGNED}, {@code BROADCAST}, {@code CONFIRMED}, {@code FAILED} ou {@code ABORTED}
     * @param code code de l'abandon ou de l'échec, s'il y en a un
     * @param txHash identifiant de la transaction en cours
     */
    record ExecutionStatus(String state, String code, String txHash, String confirmedTxHash) {
    }

    /** Clé créée dans le HSM par la passerelle, avec l'adresse à inscrire dans la configuration. */
    record CreatedKey(String keyRef, String publicKey, String address) {
    }

    /** Publie une version de configuration : la version initiale (sans approbation) ou la suivante. */
    void publish(byte[] configEnvelope, List<byte[]> approvalEnvelopes);

    /** Fait créer une clé dans le HSM pour un futur compte. */
    CreatedKey createKey();

    /** Présente un dossier d'autorisation. */
    ExecutionStatus submit(Dossier dossier);

    /** Suit l'exécution d'une intention. */
    ExecutionStatus execution(String intentHash);

    /** Solde d'une adresse, en wei. */
    String balance(String address, String network);
}
