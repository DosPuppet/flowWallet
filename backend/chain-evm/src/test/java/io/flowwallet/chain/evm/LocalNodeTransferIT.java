package io.flowwallet.chain.evm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import io.flowwallet.hsm.api.HsmClient;

/**
 * Preuve du lot 0 : une transaction EIP-1559, construite ici et signée ailleurs par un « HSM » qui
 * ne voit qu'un condensat, est acceptée par un vrai nœud Ethereum local.
 *
 * <p>Le chemin est celui que suivra la passerelle : construire, calculer le condensat, faire
 * signer, ramener {@code s} à sa forme basse, trouver l'indice de récupération, contrôler
 * l'adresse, diffuser.
 */
class LocalNodeTransferIT {

    private static final String RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    private static final BigInteger ONE_ETH = BigInteger.TEN.pow(18);
    private static final BigInteger GWEI = BigInteger.TEN.pow(9);

    private static AnvilNode node;
    private static EvmRpc rpc;

    @BeforeAll
    static void startNode() throws Exception {
        node = new AnvilNode();
        rpc = new EvmRpc(node.url());
    }

    @AfterAll
    static void stopNode() {
        if (rpc != null) {
            rpc.close();
        }
        if (node != null) {
            node.close();
        }
    }

    private static UnsignedTransaction transferFrom(String account, BigInteger valueWei) throws Exception {
        BigInteger tip = GWEI;
        BigInteger maxFee = rpc.latestBaseFee().multiply(BigInteger.TWO).add(tip);
        return UnsignedTransaction.of(new Eip1559Transfer(
                rpc.chainId(), rpc.pendingNonce(account), tip, maxFee, Eip1559Transfer.TRANSFER_GAS, RECIPIENT, valueWei));
    }

    private static TransactionReceipt waitForReceipt(String hash) throws Exception {
        for (int i = 0; i < 100; i++) {
            var receipt = rpc.receipt(hash);
            if (receipt.isPresent()) {
                return receipt.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("pas de reçu pour " + hash);
    }

    @ParameterizedTest(name = "s rendu en forme haute par le HSM : {0}")
    @ValueSource(booleans = {false, true})
    void transferSignedByAnExternalHsmIsAcceptedByTheNode(boolean hsmReturnsHighS) throws Exception {
        HsmClient hsm = new InMemoryHsm(hsmReturnsHighS);
        String keyRef = hsm.createKey();
        String account = SignatureAssembler.addressOf(hsm.publicKey(keyRef));
        node.setBalance(account, "0x" + ONE_ETH.toString(16));
        BigInteger recipientBefore = rpc.balance(RECIPIENT);
        BigInteger value = ONE_ETH.divide(BigInteger.valueOf(4));

        UnsignedTransaction transaction = transferFrom(account, value);
        byte[] signature = hsm.signDigest(keyRef, transaction.digest());
        SignedTransaction signed = SignatureAssembler.assemble(transaction, signature, account);
        String hash = rpc.sendRawTransaction(signed);
        TransactionReceipt receipt = waitForReceipt(hash);

        assertThat(hash).isEqualTo(signed.hash());
        assertThat(receipt.isStatusOK()).isTrue();
        assertThat(receipt.getFrom()).isEqualToIgnoringCase(account);
        assertThat(receipt.getTo()).isEqualToIgnoringCase(RECIPIENT);
        assertThat(receipt.getType()).isEqualTo("0x2");
        assertThat(rpc.balance(RECIPIENT).subtract(recipientBefore)).isEqualTo(value);
        BigInteger fees = receipt.getGasUsed().multiply(new BigInteger(receipt.getEffectiveGasPrice().substring(2), 16));
        assertThat(rpc.balance(account)).isEqualTo(ONE_ETH.subtract(value).subtract(fees));
        assertThat(rpc.pendingNonce(account)).isEqualTo(BigInteger.ONE);
    }

    @Test
    void signatureFromAnotherHsmKeyNeverReachesTheNode() throws Exception {
        HsmClient hsm = new InMemoryHsm(false);
        String accountKey = hsm.createKey();
        String otherKey = hsm.createKey();
        String account = SignatureAssembler.addressOf(hsm.publicKey(accountKey));
        node.setBalance(account, "0x" + ONE_ETH.toString(16));

        UnsignedTransaction transaction = transferFrom(account, GWEI);
        byte[] signature = hsm.signDigest(otherKey, transaction.digest());

        assertThatThrownBy(() -> SignatureAssembler.assemble(transaction, signature, account))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rpc.pendingNonce(account)).isEqualTo(BigInteger.ZERO);
    }
}
