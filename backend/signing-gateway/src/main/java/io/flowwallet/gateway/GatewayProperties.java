package io.flowwallet.gateway;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Réglages de la passerelle, lus au démarrage.
 *
 * <p>L'ancre et les deux jetons n'ont pas de valeur par défaut : sans eux le service refuse de
 * démarrer.
 *
 * @param anchor empreinte de la version initiale de la configuration, inscrite à la main
 * @param accessToken jeton que présente le serveur de workflows
 * @param hsm adresse du HSM et jeton pour l'appeler
 * @param networks points d'accès JSON-RPC, par identifiant de réseau de la configuration
 * @param priorityFeeWei pourboire proposé au réseau, en wei par unité de gaz
 * @param allowedOrigins origines web admises à lire la configuration courante
 */
@ConfigurationProperties("gateway")
public record GatewayProperties(
        String anchor,
        String accessToken,
        Hsm hsm,
        Map<String, Network> networks,
        BigInteger priorityFeeWei,
        List<String> allowedOrigins) {

    /** Longueur minimale d'un jeton. */
    public static final int MIN_TOKEN_LENGTH = 32;

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    /** Accès au HSM. */
    public record Hsm(String url, String accessToken) {

        @Override
        public String toString() {
            return "Hsm[url=" + url + "]";
        }
    }

    /** Point d'accès d'un réseau. */
    public record Network(String rpcUrl) {
    }

    public GatewayProperties {
        if (anchor == null || !HASH.matcher(anchor).matches()) {
            throw new IllegalArgumentException(
                    "gateway.anchor (GATEWAY_ANCHOR) est absente ou n'est pas une empreinte de 64 chiffres hexadécimaux");
        }
        if (accessToken == null || accessToken.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                    "gateway.access-token (GATEWAY_ACCESS_TOKEN) est absent ou fait moins de " + MIN_TOKEN_LENGTH + " caractères");
        }
        if (hsm == null || hsm.url() == null || hsm.accessToken() == null || hsm.accessToken().length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                    "gateway.hsm.url ou gateway.hsm.access-token (GATEWAY_HSM_ACCESS_TOKEN) est absent ou trop court");
        }
        networks = networks == null ? Map.of() : Map.copyOf(networks);
        allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
        if (priorityFeeWei == null) {
            priorityFeeWei = BigInteger.valueOf(1_000_000_000L);
        }
    }

    /** Ne jamais afficher les jetons. */
    @Override
    public String toString() {
        return "GatewayProperties[anchor=" + anchor + ", hsm=" + hsm + ", networks=" + networks.keySet() + "]";
    }
}
