package io.flowwallet.chain.evm;

import java.math.BigInteger;
import java.util.regex.Pattern;

/**
 * Transfert d'ETH au format EIP-1559 (transaction de type 2), avant signature.
 *
 * @param chainId identifiant du réseau (31337 pour le nœud local, 11155111 pour Sepolia)
 * @param nonce numéro d'ordre de la transaction pour le compte émetteur
 * @param maxPriorityFeePerGas pourboire maximal par unité de gaz, en wei
 * @param maxFeePerGas prix maximal par unité de gaz, en wei
 * @param gasLimit quantité maximale de gaz (21 000 pour un simple transfert)
 * @param to adresse du destinataire : {@code 0x} suivi de 40 chiffres hexadécimaux minuscules
 * @param valueWei montant transféré, en wei
 */
public record Eip1559Transfer(
        long chainId,
        BigInteger nonce,
        BigInteger maxPriorityFeePerGas,
        BigInteger maxFeePerGas,
        BigInteger gasLimit,
        String to,
        BigInteger valueWei) {

    /** Gaz consommé par un transfert d'ETH vers un compte sans code. */
    public static final BigInteger TRANSFER_GAS = BigInteger.valueOf(21_000);

    private static final Pattern ADDRESS = Pattern.compile("0x[0-9a-f]{40}");

    public Eip1559Transfer {
        if (chainId <= 0) {
            throw new IllegalArgumentException("chainId doit être positif");
        }
        if (nonce.signum() < 0 || maxPriorityFeePerGas.signum() < 0 || maxFeePerGas.signum() < 0
                || gasLimit.signum() <= 0 || valueWei.signum() < 0) {
            throw new IllegalArgumentException("valeur négative dans la transaction");
        }
        if (maxPriorityFeePerGas.compareTo(maxFeePerGas) > 0) {
            throw new IllegalArgumentException("le pourboire dépasse le prix maximal");
        }
        if (!ADDRESS.matcher(to).matches()) {
            throw new IllegalArgumentException("adresse du destinataire mal formée");
        }
    }
}
