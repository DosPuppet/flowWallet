package io.flowwallet.workflow;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Suit à intervalles réguliers les transactions en cours : expirations, et issue des envois
 * auprès de la passerelle.
 */
@Component
class TransactionTracker {

    private final Transactions transactions;
    private final ChainStore chains;

    TransactionTracker(Transactions transactions, ChainStore chains) {
        this.transactions = transactions;
        this.chains = chains;
    }

    @Scheduled(initialDelayString = "${workflow.track-interval-ms:2000}", fixedDelayString = "${workflow.track-interval-ms:2000}")
    void track() {
        if (chains.chain().isPresent()) {
            transactions.track();
        }
    }
}
