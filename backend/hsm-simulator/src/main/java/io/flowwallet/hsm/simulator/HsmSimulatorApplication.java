package io.flowwallet.hsm.simulator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Point d'entrée du service {@code hsm-simulator}.
 *
 * <p>HSM simulé : crée des clés, rend une clé publique, signe un condensat ; ne vérifie aucune règle, n'exporte rien.
 */
@SpringBootApplication
public class HsmSimulatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(HsmSimulatorApplication.class, args);
    }
}
