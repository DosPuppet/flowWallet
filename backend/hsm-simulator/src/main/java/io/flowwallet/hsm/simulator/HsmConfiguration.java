package io.flowwallet.hsm.simulator;

import java.security.SecureRandom;
import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Assemblage du HSM simulé : magasin de clés, journal, coffre.
 *
 * <p>L'ordre compte : le journal et le magasin sont ouverts et vérifiés avant que le service
 * n'accepte un appel. Si l'un des deux est altéré, le démarrage échoue.
 */
@Configuration
@EnableConfigurationProperties(HsmProperties.class)
class HsmConfiguration {

    static final String KEYSTORE_FILE = "keystore.json";
    static final String JOURNAL_FILE = "journal.jsonl";

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SecureRandom secureRandom() {
        return new SecureRandom();
    }

    @Bean
    Journal journal(HsmProperties properties, Clock clock) {
        return new Journal(properties.dataDir().resolve(JOURNAL_FILE), clock);
    }

    @Bean
    EncryptedKeyStore keyStore(HsmProperties properties, SecureRandom random) {
        return new EncryptedKeyStore(properties.dataDir().resolve(KEYSTORE_FILE), properties.masterKeyBytes(), random);
    }

    @Bean
    KeyVault keyVault(EncryptedKeyStore store, Journal journal, SecureRandom random, Clock clock) {
        return new KeyVault(store, journal, random, clock);
    }
}
