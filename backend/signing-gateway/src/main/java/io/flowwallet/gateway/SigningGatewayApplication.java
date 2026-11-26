package io.flowwallet.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Point d'entrée du service {@code signing-gateway}.
 *
 * <p>Passerelle de signature : vérifie règles et validations ; seule à appeler le HSM et le réseau blockchain.
 */
@SpringBootApplication
public class SigningGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(SigningGatewayApplication.class, args);
    }
}
