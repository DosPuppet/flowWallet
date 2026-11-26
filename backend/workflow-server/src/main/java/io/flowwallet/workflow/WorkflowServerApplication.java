package io.flowwallet.workflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Point d'entrée du service {@code workflow-server}.
 *
 * <p>Serveur de workflows : orchestre les transactions ; ne peut ni fabriquer une validation ni faire signer.
 */
@SpringBootApplication
public class WorkflowServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkflowServerApplication.class, args);
    }
}
