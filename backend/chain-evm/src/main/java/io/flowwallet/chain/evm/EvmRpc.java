package io.flowwallet.chain.evm;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Optional;

import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.response.EthSendTransaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.protocol.http.HttpService;

/**
 * Accès JSON-RPC à un nœud Ethereum : le nœud local (anvil) ou un point d'accès Sepolia.
 *
 * <p>Seule la passerelle de signature parle au réseau blockchain.
 */
public final class EvmRpc implements AutoCloseable {

    private final Web3j web3j;

    /** @param url adresse du point d'accès, par exemple {@code http://127.0.0.1:8545} */
    public EvmRpc(String url) {
        this.web3j = Web3j.build(new HttpService(url));
    }

    /** Identifiant du réseau annoncé par le nœud. */
    public long chainId() throws IOException {
        return web3j.ethChainId().send().getChainId().longValueExact();
    }

    /** Prochain nonce du compte, transactions en attente comprises. */
    public BigInteger pendingNonce(String address) throws IOException {
        return web3j.ethGetTransactionCount(address, DefaultBlockParameterName.PENDING).send().getTransactionCount();
    }

    /** Solde du compte, en wei. */
    public BigInteger balance(String address) throws IOException {
        return web3j.ethGetBalance(address, DefaultBlockParameterName.LATEST).send().getBalance();
    }

    /** Frais de base du dernier bloc, en wei par unité de gaz. */
    public BigInteger latestBaseFee() throws IOException {
        return web3j.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().getBlock().getBaseFeePerGas();
    }

    /**
     * Diffuse une transaction signée.
     *
     * @return l'identifiant de la transaction
     * @throws IOException si le nœud est injoignable
     * @throws IllegalStateException si le nœud refuse la transaction
     */
    public String sendRawTransaction(SignedTransaction transaction) throws IOException {
        EthSendTransaction response = web3j.ethSendRawTransaction(transaction.hex()).send();
        if (response.hasError()) {
            throw new IllegalStateException("transaction refusée par le nœud : " + response.getError().getMessage());
        }
        return response.getTransactionHash();
    }

    /** Reçu de la transaction, s'il existe déjà. */
    public Optional<TransactionReceipt> receipt(String transactionHash) throws IOException {
        return web3j.ethGetTransactionReceipt(transactionHash).send().getTransactionReceipt();
    }

    /** Vrai si le nœud connaît cette transaction, minée ou encore en attente. */
    public boolean knows(String transactionHash) throws IOException {
        return web3j.ethGetTransactionByHash(transactionHash).send().getTransaction().isPresent();
    }

    @Override
    public void close() {
        web3j.shutdown();
    }
}
