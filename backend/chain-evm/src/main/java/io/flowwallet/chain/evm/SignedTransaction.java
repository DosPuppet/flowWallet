package io.flowwallet.chain.evm;

import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

/**
 * Transaction signée, prête à être diffusée.
 *
 * @param encoded octets de la transaction signée
 * @param yParity indice de récupération retenu (0 ou 1)
 */
public record SignedTransaction(byte[] encoded, int yParity) {

    /** La transaction en hexadécimal, telle que l'attend {@code eth_sendRawTransaction}. */
    public String hex() {
        return Numeric.toHexString(encoded);
    }

    /** Identifiant de la transaction sur le réseau : Keccak-256 des octets signés. */
    public String hash() {
        return Numeric.toHexString(Hash.sha3(encoded));
    }
}
