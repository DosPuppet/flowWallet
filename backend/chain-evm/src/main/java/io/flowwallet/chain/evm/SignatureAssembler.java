package io.flowwallet.chain.evm;

import java.math.BigInteger;
import java.util.Arrays;

import org.web3j.crypto.ECDSASignature;
import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.utils.Numeric;

/**
 * Assemble une transaction avec une signature produite ailleurs (par le HSM).
 *
 * <p>Un HSM rend une signature ECDSA brute {@code r || s} : il ne connaît ni la règle
 * d'Ethereum sur la forme basse de {@code s} (EIP-2), ni l'indice de récupération. Les deux sont
 * calculés ici, et l'adresse retrouvée à partir de la signature doit être celle du compte : une
 * signature faite par une autre clé est refusée avant toute diffusion.
 */
public final class SignatureAssembler {

    /** Ordre du groupe de la courbe secp256k1. */
    static final BigInteger N =
            new BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16);

    private static final BigInteger HALF_N = N.shiftRight(1);

    /**
     * Convention de web3j pour une transaction EIP-1559 (vérifiée au lot 0) : le champ {@code v}
     * de {@code SignatureData} vaut 27 + indice de récupération, et web3j écrit dans la
     * transaction l'indice lui-même (0 ou 1).
     */
    private static final int WEB3J_V_OFFSET = 27;

    private SignatureAssembler() {
    }

    /**
     * Assemble la transaction signée.
     *
     * @param transaction transaction dont le condensat a été signé
     * @param rawSignature signature brute de 64 octets, {@code r || s}, telle que la rend le HSM
     * @param accountAddress adresse du compte émetteur ({@code 0x} + 40 chiffres hexadécimaux)
     * @throws IllegalArgumentException si la signature est mal formée ou n'est pas celle du compte
     */
    public static SignedTransaction assemble(UnsignedTransaction transaction, byte[] rawSignature, String accountAddress) {
        if (rawSignature.length != 64) {
            throw new IllegalArgumentException("signature brute de 64 octets attendue");
        }
        BigInteger r = new BigInteger(1, Arrays.copyOfRange(rawSignature, 0, 32));
        BigInteger s = new BigInteger(1, Arrays.copyOfRange(rawSignature, 32, 64));
        if (r.signum() <= 0 || r.compareTo(N) >= 0 || s.signum() <= 0 || s.compareTo(N) >= 0) {
            throw new IllegalArgumentException("r ou s hors de l'intervalle [1, n-1]");
        }
        // Forme basse de s : (r, n - s) est une signature aussi valide que (r, s), et Ethereum
        // n'accepte que celle dont s est dans la moitié basse.
        if (s.compareTo(HALF_N) > 0) {
            s = N.subtract(s);
        }

        byte[] digest = transaction.digest();
        String expected = Numeric.cleanHexPrefix(accountAddress).toLowerCase();
        ECDSASignature signature = new ECDSASignature(r, s);
        for (int yParity = 0; yParity <= 1; yParity++) {
            BigInteger publicKey = Sign.recoverFromSignature(yParity, signature, digest);
            if (publicKey != null && Keys.getAddress(publicKey).equals(expected)) {
                Sign.SignatureData data = new Sign.SignatureData(
                        (byte) (WEB3J_V_OFFSET + yParity),
                        Numeric.toBytesPadded(r, 32),
                        Numeric.toBytesPadded(s, 32));
                return new SignedTransaction(TransactionEncoder.encode(transaction.raw(), data), yParity);
            }
        }
        throw new IllegalArgumentException("la signature n'est pas celle du compte " + accountAddress);
    }

    /**
     * Adresse Ethereum d'une clé publique secp256k1.
     *
     * @param uncompressedPoint point non compressé de 65 octets ({@code 0x04 || X || Y}), tel que
     *     le rend le HSM
     * @return {@code 0x} suivi de 40 chiffres hexadécimaux minuscules
     */
    public static String addressOf(byte[] uncompressedPoint) {
        if (uncompressedPoint.length != 65 || uncompressedPoint[0] != 0x04) {
            throw new IllegalArgumentException("point non compressé de 65 octets attendu");
        }
        BigInteger publicKey = new BigInteger(1, Arrays.copyOfRange(uncompressedPoint, 1, 65));
        return "0x" + Keys.getAddress(publicKey);
    }
}
