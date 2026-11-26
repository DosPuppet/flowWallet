package io.flowwallet.chain.evm;

import org.web3j.crypto.Hash;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;

/**
 * Transaction construite, prête à être signée ailleurs.
 *
 * <p>La passerelle construit la transaction à partir de l'intention approuvée, en calcule le
 * condensat et n'envoie que ce condensat au HSM.
 */
public final class UnsignedTransaction {

    private final Eip1559Transfer transfer;
    private final RawTransaction raw;

    private UnsignedTransaction(Eip1559Transfer transfer, RawTransaction raw) {
        this.transfer = transfer;
        this.raw = raw;
    }

    /** Construit la transaction non signée d'un transfert. */
    public static UnsignedTransaction of(Eip1559Transfer transfer) {
        RawTransaction raw = RawTransaction.createEtherTransaction(
                transfer.chainId(),
                transfer.nonce(),
                transfer.gasLimit(),
                transfer.to(),
                transfer.valueWei(),
                transfer.maxPriorityFeePerGas(),
                transfer.maxFeePerGas());
        return new UnsignedTransaction(transfer, raw);
    }

    public Eip1559Transfer transfer() {
        return transfer;
    }

    /** Octets à signer : {@code 0x02 || rlp([chainId, nonce, …, accessList])} (EIP-1559). */
    public byte[] encoded() {
        return TransactionEncoder.encode(raw);
    }

    /** Condensat de 32 octets à faire signer : Keccak-256 de {@link #encoded()}. */
    public byte[] digest() {
        return Hash.sha3(encoded());
    }

    RawTransaction raw() {
        return raw;
    }
}
