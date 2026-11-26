package io.flowwallet.workflow;

import java.util.ArrayList;
import java.util.List;

import io.flowwallet.custody.rules.TransactionRules.Dossier;
import io.flowwallet.support.ApiException;

/**
 * Passerelle de test : elle note ce qu'on lui présente et répond ce que le test a prévu.
 *
 * <p>Elle ne vérifie rien : les tests du serveur de workflows portent sur ce que le serveur fait
 * de ses réponses. La vraie passerelle est éprouvée dans son module, et la pile entière par
 * l'outillage Python.
 */
final class FakeGateway implements Gateway {

    /** Refus à rendre à la prochaine publication, ou {@code null}. */
    volatile ApiException publishRefusal;
    /** Refus à rendre au prochain dossier, ou {@code null}. */
    volatile ApiException submitRefusal;
    /** État rendu pour toute exécution. */
    volatile ExecutionStatus status = new ExecutionStatus("BROADCAST", null, "0x" + "ab".repeat(32), null);

    final List<Integer> publishedApprovalCounts = new ArrayList<>();
    final List<Dossier> submitted = new ArrayList<>();

    void reset() {
        publishRefusal = null;
        submitRefusal = null;
        status = new ExecutionStatus("BROADCAST", null, "0x" + "ab".repeat(32), null);
        publishedApprovalCounts.clear();
        submitted.clear();
    }

    @Override
    public void publish(byte[] configEnvelope, List<byte[]> approvalEnvelopes) {
        if (publishRefusal != null) {
            throw publishRefusal;
        }
        publishedApprovalCounts.add(approvalEnvelopes.size());
    }

    @Override
    public CreatedKey createKey() {
        return new CreatedKey("ref-" + "0".repeat(32), "04" + "00".repeat(64), "0x" + "00".repeat(20));
    }

    @Override
    public ExecutionStatus submit(Dossier dossier) {
        if (submitRefusal != null) {
            throw submitRefusal;
        }
        submitted.add(dossier);
        return status;
    }

    @Override
    public ExecutionStatus execution(String intentHash) {
        return status;
    }

    @Override
    public String balance(String address, String network) {
        return "1000";
    }
}
