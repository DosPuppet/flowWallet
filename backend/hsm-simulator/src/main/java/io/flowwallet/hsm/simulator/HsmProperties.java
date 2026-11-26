package io.flowwallet.hsm.simulator;

import java.nio.file.Path;
import java.util.HexFormat;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Réglages du HSM simulé, lus au démarrage.
 *
 * <p>Les deux secrets n'ont pas de valeur par défaut : sans eux le service refuse de démarrer.
 * En local, ils se donnent par les variables d'environnement {@code HSM_ACCESS_TOKEN} et
 * {@code HSM_MASTER_KEY}.
 *
 * @param accessToken jeton que la passerelle présente à chaque appel ; 32 caractères au moins
 * @param masterKey clé maîtresse qui chiffre les clés au repos : 32 octets en hexadécimal
 * @param dataDir dossier du magasin de clés et du journal
 */
@ConfigurationProperties("hsm")
public record HsmProperties(String accessToken, String masterKey, Path dataDir) {

    /** Longueur minimale du jeton d'accès. */
    public static final int MIN_TOKEN_LENGTH = 32;

    private static final Pattern MASTER_KEY = Pattern.compile("[0-9a-fA-F]{64}");

    public HsmProperties {
        if (accessToken == null || accessToken.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                    "hsm.access-token (HSM_ACCESS_TOKEN) est absent ou fait moins de " + MIN_TOKEN_LENGTH + " caractères");
        }
        if (masterKey == null || !MASTER_KEY.matcher(masterKey).matches()) {
            throw new IllegalArgumentException(
                    "hsm.master-key (HSM_MASTER_KEY) est absente ou n'est pas faite de 64 chiffres hexadécimaux");
        }
        if (dataDir == null) {
            dataDir = Path.of("var", "hsm");
        }
    }

    /** Octets de la clé maîtresse. */
    byte[] masterKeyBytes() {
        return HexFormat.of().parseHex(masterKey);
    }

    /** Ne jamais afficher les secrets, même dans un message d'erreur ou une trace. */
    @Override
    public String toString() {
        return "HsmProperties[dataDir=" + dataDir + "]";
    }
}
