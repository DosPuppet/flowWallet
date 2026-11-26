package io.flowwallet.gateway;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import io.flowwallet.chain.evm.Eip1559Transfer;
import io.flowwallet.chain.evm.EvmRpc;
import io.flowwallet.chain.evm.SignatureAssembler;
import io.flowwallet.chain.evm.SignedTransaction;
import io.flowwallet.chain.evm.UnsignedTransaction;
import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Account;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Network;
import io.flowwallet.custody.rules.TransactionRules;
import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.custody.rules.TransactionRules.VerifiedDossier;
import io.flowwallet.gateway.Execution.Attempt;
import io.flowwallet.gateway.Execution.State;
import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.support.ApiException;

/**
 * Le chemin de signature : du dossier d'autorisation à la transaction minée.
 *
 * <p>Les contrôles sont ceux du plan, dans l'ordre :
 *
 * <ol start="0">
 *   <li>lecture stricte du dossier (l'authentification de l'appelant est faite en amont) ;
 *   <li>intention déjà connue : on rend ou on reprend l'exécution enregistrée, sans rien rejuger ;
 *   <li value="2">à 8 : règles du dossier ({@code TransactionRules.verifyDossier}) ;
 *   <li value="9">frais et solde sous les plafonds, avant toute réservation ;
 *   <li>verrou du compte, refus si une exécution est en cours, nonce réservé, transaction non
 *       signée enregistrée ;
 *   <li>signature par le HSM, mise en forme, contrôle de l'adresse ;
 *   <li>transaction signée enregistrée, puis diffusée ;
 *   <li>journal : chaque issue y laisse son code.
 * </ol>
 *
 * <p>Chaque étape est enregistrée avant la suivante : après un arrêt brutal, {@link #advance}
 * reprend l'exécution là où elle en était, sans jamais signer autre chose ni réserver un second
 * nonce. Il n'existe pas de mode « à blanc ».
 */
@Component
class ExecutionService {

    private static final Logger LOG = LoggerFactory.getLogger(ExecutionService.class);
    private static final HexFormat HEX = HexFormat.of();
    private static final BigInteger GAS = Eip1559Transfer.TRANSFER_GAS;

    private final ConfigStore config;
    private final ExecutionRepository repository;
    private final GatewayJournal journal;
    private final NodeRegistry nodes;
    private final HsmClient hsm;
    private final GatewayProperties properties;
    private final TransactionTemplate transactions;
    private final Clock clock;

    ExecutionService(
            ConfigStore config,
            ExecutionRepository repository,
            GatewayJournal journal,
            NodeRegistry nodes,
            HsmClient hsm,
            GatewayProperties properties,
            TransactionTemplate transactions,
            Clock clock) {
        this.config = config;
        this.repository = repository;
        this.journal = journal;
        this.nodes = nodes;
        this.hsm = hsm;
        this.properties = properties;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Frais retenus pour une transaction. */
    private record Fees(BigInteger maxPriorityFee, BigInteger maxFee) {
    }

    /** Une étape qui n'a pas abouti : à réessayer plus tard, ou définitivement refusée. */
    private static final class StepFailure extends Exception {

        private static final long serialVersionUID = 1L;

        private final String code;
        private final boolean definitive;

        StepFailure(String code, boolean definitive, String detail) {
            super(detail);
            this.code = code;
            this.definitive = definitive;
        }
    }

    // --- Présentation d'un dossier -------------------------------------------------------------

    /**
     * Reçoit un dossier d'autorisation et mène l'exécution aussi loin que possible.
     *
     * @return l'exécution, dans l'état où elle se trouve en fin d'appel
     * @throws ProtocolException si le dossier enfreint une règle : rien n'est alors enregistré
     * @throws ApiException pour un refus propre à la passerelle ({@code GW_*})
     */
    Execution submit(Dossier dossier) throws ProtocolException {
        String intentHash = null;
        try {
            // Contrôle 0 : lecture stricte ; l'empreinte de l'intention identifie l'exécution.
            intentHash = EnvelopeCodec.parse(dossier.intent()).contentHash();

            // Contrôle 1 : une intention ne s'exécute qu'une fois.
            if (repository.find(intentHash).isEmpty()) {
                // Contrôles 2 à 8.
                VerifiedDossier verified =
                        TransactionRules.verifyDossier(config.requireChain(), dossier, clock.instant().getEpochSecond());
                // Contrôles 9 et 10.
                reserve(intentHash, verified, dossier);
            }
            journal.record("DOSSIER", GatewayCodes.OK, intentHash, null);
        } catch (ProtocolException e) {
            journal.record("DOSSIER", e.code().name(), intentHash, e.getMessage());
            throw e;
        } catch (ApiException e) {
            journal.record("DOSSIER", e.code(), intentHash, null);
            throw e;
        }
        // Contrôles 11 et 12.
        return advance(intentHash);
    }

    /** Contrôle 9, puis contrôle 10 sous le verrou du compte. */
    private void reserve(String intentHash, VerifiedDossier verified, Dossier dossier) {
        Account account = verified.currentAccount();
        Network network = verified.currentNetwork();
        BigInteger value = verified.context().intent().params().amountWei();
        String to = verified.context().intent().params().to();
        EvmRpc node = nodes.node(network.id());
        try {
            if (node.chainId() != network.chainId()) {
                throw new ApiException(422, GatewayCodes.CHAIN_MISMATCH);
            }
            Fees fees = fees(node, network, null);
            checkBalance(node, account.address(), value, fees);

            transactions.executeWithoutResult(status -> {
                repository.lockAccount(account.address(), network.chainId());
                if (repository.find(intentHash).isPresent()) {
                    // La même intention, présentée deux fois en même temps : l'autre appel l'a enregistrée.
                    return;
                }
                if (repository.hasPending(account.address(), network.chainId())) {
                    throw new ApiException(409, GatewayCodes.EXECUTION_PENDING);
                }
                BigInteger nonce = pendingNonce(node, account.address());
                UnsignedTransaction transaction = UnsignedTransaction.of(new Eip1559Transfer(
                        network.chainId(), nonce, fees.maxPriorityFee(), fees.maxFee(), GAS, to, value));
                Attempt first = new Attempt(1, fees.maxFee(), fees.maxPriorityFee(), HEX.formatHex(transaction.digest()), null, null);
                repository.insert(
                        new Execution(
                                intentHash, State.RESERVED, null, account.id(), account.address(), account.keyRef(),
                                network.id(), network.chainId(), to, value, GAS, nonce, List.of(first), null),
                        encode(dossier));
            });
        } catch (IOException e) {
            throw new ApiException(503, GatewayCodes.NODE_UNAVAILABLE, e);
        }
    }

    private static BigInteger pendingNonce(EvmRpc node, String address) {
        try {
            return node.pendingNonce(address);
        } catch (IOException e) {
            throw new ApiException(503, GatewayCodes.NODE_UNAVAILABLE, e);
        }
    }

    /**
     * Frais d'une transaction : deux fois les frais de base du dernier bloc, plus le pourboire.
     *
     * @param above frais d'une tentative à remplacer, ou {@code null} : le réseau n'accepte un
     *     remplacement que s'il paie au moins un huitième de plus
     * @throws ApiException {@code GW_FEE_ABOVE_CAP} si les plafonds de la configuration sont dépassés
     */
    private Fees fees(EvmRpc node, Network network, Attempt above) throws IOException {
        BigInteger tip = properties.priorityFeeWei().min(network.maxPriorityFeePerGasWei());
        BigInteger maxFee = node.latestBaseFee().multiply(BigInteger.TWO).add(tip);
        if (above != null) {
            tip = tip.max(bumped(above.maxPriorityFee()));
            maxFee = maxFee.max(bumped(above.maxFee()));
        }
        if (tip.compareTo(network.maxPriorityFeePerGasWei()) > 0 || maxFee.compareTo(network.maxFeePerGasWei()) > 0) {
            throw new ApiException(422, GatewayCodes.FEE_ABOVE_CAP);
        }
        return new Fees(tip, maxFee);
    }

    private static BigInteger bumped(BigInteger fee) {
        return fee.multiply(BigInteger.valueOf(1125)).divide(BigInteger.valueOf(1000)).add(BigInteger.ONE);
    }

    private static void checkBalance(EvmRpc node, String address, BigInteger value, Fees fees) throws IOException {
        if (node.balance(address).compareTo(value.add(GAS.multiply(fees.maxFee()))) < 0) {
            throw new ApiException(422, GatewayCodes.INSUFFICIENT_BALANCE);
        }
    }

    /** Le dossier tel qu'il a été reçu, gardé avec l'exécution. */
    private static String encode(Dossier dossier) {
        StringBuilder json = new StringBuilder("{\"intent\":\"").append(Base64Url.encode(dossier.intent())).append("\",\"validations\":[");
        for (int i = 0; i < dossier.validations().size(); i++) {
            json.append(i == 0 ? "\"" : ",\"").append(Base64Url.encode(dossier.validations().get(i))).append('"');
        }
        return json.append("],\"sendOrder\":\"").append(Base64Url.encode(dossier.sendOrder())).append("\"}").toString();
    }

    // --- Avancement d'une exécution ------------------------------------------------------------

    /** L'exécution d'une intention. */
    Execution get(String intentHash) {
        return repository.find(intentHash).orElseThrow(() -> new ApiException(404, GatewayCodes.EXECUTION_UNKNOWN));
    }

    /**
     * Fait avancer une exécution : signe ce qui est réservé, diffuse ce qui est signé, confirme ce
     * qui est diffusé. Sans effet sur une exécution terminée.
     *
     * <p>Appelée à la présentation du dossier, puis à intervalles réguliers et au démarrage : c'est
     * elle qui reprend une exécution interrompue. Une panne du HSM ou du nœud laisse l'exécution
     * dans son état ; l'appel suivant réessaie.
     */
    synchronized Execution advance(String intentHash) {
        Execution execution = get(intentHash);
        while (execution.state().isPending()) {
            State before = execution.state();
            switch (before) {
                case RESERVED -> signReserved(execution);
                case SIGNED -> broadcast(execution);
                default -> confirm(execution);
            }
            execution = get(intentHash);
            if (execution.state() == before) {
                break;
            }
        }
        return execution;
    }

    /** Reprend toutes les exécutions en cours. */
    void resumeAll() {
        for (String intentHash : repository.pending()) {
            try {
                advance(intentHash);
            } catch (RuntimeException e) {
                LOG.warn("reprise de l'exécution {} impossible pour l'instant : {}", intentHash, e.toString());
            }
        }
    }

    private static UnsignedTransaction rebuild(Execution execution, Attempt attempt) {
        return UnsignedTransaction.of(new Eip1559Transfer(
                execution.chainId(), execution.nonce(), attempt.maxPriorityFee(), attempt.maxFee(),
                execution.gasLimit(), execution.toAddress(), execution.valueWei()));
    }

    /** Contrôle 11 sur une exécution réservée : un refus définitif l'abandonne, une panne la laisse en l'état. */
    private void signReserved(Execution execution) {
        try {
            sign(execution, execution.latest());
        } catch (StepFailure failure) {
            if (failure.definitive) {
                abort(execution, failure.code, failure.getMessage());
            } else {
                journal.record("SIGNATURE", failure.code, execution.intentHash(), failure.getMessage());
            }
        }
    }

    /**
     * Contrôle 11 : signature par le HSM, forme basse de {@code s}, indice de récupération, et
     * l'adresse retrouvée doit être celle du compte. Puis première moitié du contrôle 12 : la
     * transaction signée est enregistrée avant d'être diffusée.
     */
    private void sign(Execution execution, Attempt attempt) throws StepFailure {
        UnsignedTransaction transaction = rebuild(execution, attempt);
        if (!HEX.formatHex(transaction.digest()).equals(attempt.digest())) {
            // La transaction reconstruite n'est pas celle qui a été réservée : on ne signe pas.
            throw new StepFailure(GatewayCodes.SIGNATURE_MISMATCH, true, "condensat différent de celui de la réservation");
        }
        byte[] rawSignature;
        try {
            rawSignature = hsm.signDigest(execution.keyRef(), transaction.digest());
        } catch (HsmException e) {
            if (e.reason() == HsmException.Reason.KEY_UNKNOWN) {
                throw new StepFailure(GatewayCodes.HSM_KEY_UNKNOWN, true, null);
            }
            throw new StepFailure(GatewayCodes.HSM_UNAVAILABLE, false, e.code());
        }
        SignedTransaction signed;
        try {
            signed = SignatureAssembler.assemble(transaction, rawSignature, execution.address());
        } catch (IllegalArgumentException e) {
            throw new StepFailure(GatewayCodes.SIGNATURE_MISMATCH, true, e.getMessage());
        }
        transactions.executeWithoutResult(status -> {
            repository.recordSignature(execution.intentHash(), attempt.number(), signed.encoded(), signed.hash());
            if (execution.state() == State.RESERVED) {
                repository.setState(execution.intentHash(), State.SIGNED, null);
            }
        });
        journal.record("SIGNATURE", GatewayCodes.OK, execution.intentHash(), signed.hash());
    }

    /** Contrôle 12, seconde moitié : diffusion. */
    private void broadcast(Execution execution) {
        Attempt attempt = execution.latest();
        try {
            send(execution, attempt);
            repository.setState(execution.intentHash(), State.BROADCAST, null);
            journal.record("BROADCAST", GatewayCodes.OK, execution.intentHash(), attempt.txHash());
        } catch (StepFailure failure) {
            if (failure.definitive) {
                abort(execution, failure.code, failure.getMessage());
            } else {
                journal.record("BROADCAST", failure.code, execution.intentHash(), null);
            }
        }
    }

    /** Envoie une tentative au nœud ; rend la main si le nœud tient la transaction. */
    private void send(Execution execution, Attempt attempt) throws StepFailure {
        EvmRpc node = nodes.node(execution.networkId());
        try {
            try {
                node.sendRawTransaction(new SignedTransaction(attempt.signedTx(), 0));
            } catch (IllegalStateException refused) {
                // Après une reprise, le nœud peut déjà tenir cette transaction, minée ou non.
                if (!node.knows(attempt.txHash())) {
                    throw new StepFailure(GatewayCodes.BROADCAST_REFUSED, true, refused.getMessage());
                }
            }
        } catch (IOException e) {
            throw new StepFailure(GatewayCodes.NODE_UNAVAILABLE, false, null);
        }
    }

    /** Cherche le reçu de l'une des transactions diffusées pour cette exécution. */
    private void confirm(Execution execution) {
        EvmRpc node = nodes.node(execution.networkId());
        try {
            for (Attempt attempt : execution.attempts().reversed()) {
                if (attempt.txHash() == null) {
                    continue;
                }
                Optional<TransactionReceipt> receipt = node.receipt(attempt.txHash());
                if (receipt.isPresent()) {
                    boolean succeeded = receipt.get().isStatusOK();
                    repository.confirm(
                            execution.intentHash(),
                            succeeded ? State.CONFIRMED : State.FAILED,
                            succeeded ? null : GatewayCodes.TRANSACTION_REVERTED,
                            attempt.txHash());
                    journal.record(
                            "CONFIRMATION",
                            succeeded ? GatewayCodes.OK : GatewayCodes.TRANSACTION_REVERTED,
                            execution.intentHash(),
                            attempt.txHash());
                    return;
                }
            }
        } catch (IOException e) {
            // Nœud injoignable : on réessaiera.
        }
    }

    /** Abandonne une exécution qui n'a pas atteint la chaîne : le compte est libéré. */
    private void abort(Execution execution, String code, String detail) {
        repository.setState(execution.intentHash(), State.ABORTED, code);
        journal.record("ABANDON", code, execution.intentHash(), detail);
    }

    // --- Remplacement d'une transaction bloquée ------------------------------------------------

    /**
     * Remplace la transaction d'une exécution diffusée mais pas encore minée : même nonce, même
     * destinataire, même montant, frais relevés — toujours sous les plafonds de la configuration.
     *
     * <p>Le remplacement ne demande aucune nouvelle autorisation : il exécute la même intention.
     *
     * @throws ApiException {@code GW_NOT_REPLACEABLE}, {@code GW_FEE_ABOVE_CAP},
     *     {@code GW_INSUFFICIENT_BALANCE}, {@code GW_BROADCAST_REFUSED}, {@code GW_HSM_UNAVAILABLE}
     *     ou {@code GW_NODE_UNAVAILABLE}
     */
    synchronized Execution replace(String intentHash) {
        Execution execution = advance(intentHash);
        try {
            if (execution.state() != State.BROADCAST) {
                throw new ApiException(409, GatewayCodes.NOT_REPLACEABLE);
            }
            Network network = config.requireChain().head().network(execution.networkId())
                    .orElseThrow(() -> new ApiException(422, GatewayCodes.NETWORK_NOT_CONFIGURED));
            EvmRpc node = nodes.node(execution.networkId());
            Attempt previous = execution.latest();
            Fees fees;
            try {
                fees = fees(node, network, previous);
                checkBalance(node, execution.address(), execution.valueWei(), fees);
            } catch (IOException e) {
                throw new ApiException(503, GatewayCodes.NODE_UNAVAILABLE, e);
            }
            Attempt draft = new Attempt(previous.number() + 1, fees.maxFee(), fees.maxPriorityFee(), null, null, null);
            Attempt replacement = new Attempt(
                    draft.number(), draft.maxFee(), draft.maxPriorityFee(),
                    HEX.formatHex(rebuild(execution, draft).digest()), null, null);
            repository.insertAttempt(intentHash, replacement);
            try {
                sign(execution, replacement);
                send(execution, get(intentHash).latest());
            } catch (StepFailure failure) {
                // Le remplacement n'est pas parti : la tentative précédente reste la seule en course.
                repository.removeAttempt(intentHash, replacement.number());
                throw new ApiException(failure.definitive ? 422 : 503, failure.code);
            }
            journal.record("REMPLACEMENT", GatewayCodes.OK, intentHash, get(intentHash).latest().txHash());
            return get(intentHash);
        } catch (ApiException e) {
            journal.record("REMPLACEMENT", e.code(), intentHash, null);
            throw e;
        }
    }
}
