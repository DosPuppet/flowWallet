package io.flowwallet.hsm.simulator;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * État du service : sert au lancement local pour savoir que le serveur répond.
 *
 * <p>Ne rend aucune donnée métier ni aucun secret.
 */
@RestController
public class StatusController {

    /** Réponse de l'état du service. */
    public record Status(String service, String status) {
    }

    @GetMapping("/hsm/v1/status")
    public Status status() {
        return new Status("hsm-simulator", "UP");
    }
}
