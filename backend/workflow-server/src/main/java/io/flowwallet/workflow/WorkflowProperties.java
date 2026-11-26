package io.flowwallet.workflow;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Réglages du serveur de workflows, lus au démarrage.
 *
 * <p>Il n'y a ici aucun réglage menant au HSM : ce service ne connaît que la passerelle. Le jeton
 * de la passerelle et le code d'initialisation n'ont pas de valeur par défaut.
 *
 * @param gateway adresse de la passerelle et jeton pour l'appeler
 * @param bootstrapCode code qui autorise l'initialisation, tant qu'aucune configuration n'existe
 * @param publicUrl adresse sous laquelle les navigateurs joignent ce serveur
 * @param allowedOrigins origines web admises
 * @param sessionMinutes durée d'une session
 * @param challengeSeconds durée de vie d'un défi de connexion
 */
@ConfigurationProperties("workflow")
public record WorkflowProperties(
        Gateway gateway,
        String bootstrapCode,
        String publicUrl,
        List<String> allowedOrigins,
        Integer sessionMinutes,
        Integer challengeSeconds) {

    /** Longueur minimale d'un jeton ou d'un code. */
    public static final int MIN_SECRET_LENGTH = 32;

    /** Accès à la passerelle. */
    public record Gateway(String url, String accessToken) {

        @Override
        public String toString() {
            return "Gateway[url=" + url + "]";
        }
    }

    public WorkflowProperties {
        if (gateway == null || gateway.url() == null || gateway.accessToken() == null
                || gateway.accessToken().length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException(
                    "workflow.gateway.access-token (WORKFLOW_GATEWAY_ACCESS_TOKEN) est absent ou fait moins de " + MIN_SECRET_LENGTH + " caractères");
        }
        if (bootstrapCode == null || bootstrapCode.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException(
                    "workflow.bootstrap-code (WORKFLOW_BOOTSTRAP_CODE) est absent ou fait moins de " + MIN_SECRET_LENGTH + " caractères");
        }
        if (publicUrl == null) {
            publicUrl = "http://localhost:8081";
        }
        allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
        sessionMinutes = sessionMinutes == null ? 480 : sessionMinutes;
        challengeSeconds = challengeSeconds == null ? 60 : challengeSeconds;
    }

    /** Ne jamais afficher le jeton ni le code. */
    @Override
    public String toString() {
        return "WorkflowProperties[gateway=" + gateway + ", publicUrl=" + publicUrl + "]";
    }
}
