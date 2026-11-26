package io.flowwallet.gateway;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reprend à intervalles réguliers les exécutions en cours, et une première fois peu après le
 * démarrage : c'est ce qui termine une exécution interrompue par un arrêt brutal, et ce qui
 * constate qu'une transaction diffusée a été minée.
 */
@Component
class ExecutionResumer {

    private final ExecutionService executions;

    ExecutionResumer(ExecutionService executions) {
        this.executions = executions;
    }

    @Scheduled(initialDelayString = "${gateway.resume-initial-delay-ms:500}", fixedDelayString = "${gateway.resume-interval-ms:2000}")
    void resume() {
        executions.resumeAll();
    }
}
