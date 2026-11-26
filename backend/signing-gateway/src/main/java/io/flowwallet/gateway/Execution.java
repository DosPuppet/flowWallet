package io.flowwallet.gateway;

import java.math.BigInteger;
import java.util.List;

/**
 * Exécution d'une intention : la trace de ce que la passerelle a fait signer et diffusé.
 *
 * @param intentHash empreinte de l'intention ; il n'y a qu'une exécution par intention
 * @param state où en est l'exécution
 * @param code code de l'abandon ou de l'échec, s'il y en a un
 * @param nonce numéro d'ordre réservé pour le compte
 * @param attempts transactions signées pour cette exécution : la première, puis ses remplacements
 * @param confirmedTxHash transaction qui a été minée, une fois l'exécution terminée
 */
record Execution(
        String intentHash,
        State state,
        String code,
        String accountId,
        String address,
        String keyRef,
        String networkId,
        long chainId,
        String toAddress,
        BigInteger valueWei,
        BigInteger gasLimit,
        BigInteger nonce,
        List<Attempt> attempts,
        String confirmedTxHash) {

    /** États d'une exécution. */
    enum State {
        /** Nonce réservé, transaction non signée enregistrée. */
        RESERVED,
        /** Transaction signée enregistrée, pas encore diffusée. */
        SIGNED,
        /** Transaction acceptée par le nœud, pas encore minée. */
        BROADCAST,
        /** Transaction minée avec succès. */
        CONFIRMED,
        /** Transaction minée, mais en échec. */
        FAILED,
        /** Abandonnée avant d'atteindre la chaîne : le nonce n'a pas été consommé. */
        ABORTED;

        /** Vrai tant que l'exécution occupe le compte. */
        boolean isPending() {
            return this == RESERVED || this == SIGNED || this == BROADCAST;
        }
    }

    /**
     * Une transaction signée pour l'exécution.
     *
     * @param number 1 pour la première, puis 2, 3… pour ses remplacements
     * @param digest condensat que le HSM signe, en hexadécimal
     * @param signedTx transaction signée, une fois le HSM passé
     * @param txHash identifiant de la transaction sur le réseau
     */
    record Attempt(int number, BigInteger maxFee, BigInteger maxPriorityFee, String digest, byte[] signedTx, String txHash) {
    }

    /** La dernière tentative : celle qui est en cours. */
    Attempt latest() {
        return attempts.getLast();
    }
}
