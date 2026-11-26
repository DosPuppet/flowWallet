package io.flowwallet.workflow;

import io.flowwallet.support.ApiException;

/**
 * Codes de refus propres au serveur de workflows (docs/API.md, section 3). Ceux du protocole et
 * des règles sont dans {@code ErrorCode} ; ceux de la passerelle ({@code GW_*}) sont relayés tels
 * quels.
 */
public final class ApiCodes {

    /** Issue favorable, dans le journal. */
    public static final String OK = "OK";

    private ApiCodes() {
    }

    /** Pas de session, ou session expirée. */
    public static ApiException unauthorized() {
        return new ApiException(401, "API_UNAUTHORIZED");
    }

    /** La session n'a pas le rôle qu'il faut. */
    public static ApiException forbidden() {
        return new ApiException(403, "API_FORBIDDEN");
    }

    /** L'objet présenté n'est pas signé par la personne connectée. */
    public static ApiException signerMismatch() {
        return new ApiException(403, "API_SIGNER_MISMATCH");
    }

    /** Aucune configuration n'a encore été publiée. */
    public static ApiException notInitialized() {
        return new ApiException(409, "API_NOT_INITIALIZED");
    }

    public static ApiException alreadyInitialized() {
        return new ApiException(409, "API_ALREADY_INITIALIZED");
    }

    /** Code d'initialisation absent ou faux. */
    public static ApiException bootstrapCode() {
        return new ApiException(401, "API_BOOTSTRAP_CODE");
    }

    public static ApiException invitationInvalid() {
        return new ApiException(422, "API_INVITATION_INVALID");
    }

    /** Défi inconnu, expiré ou déjà utilisé. */
    public static ApiException challengeInvalid() {
        return new ApiException(422, "API_CHALLENGE_INVALID");
    }

    /** La connexion n'est pas destinée à ce serveur. */
    public static ApiException loginAudience() {
        return new ApiException(422, "API_LOGIN_AUDIENCE");
    }

    public static ApiException loginExpired() {
        return new ApiException(422, "API_LOGIN_EXPIRED");
    }

    /** Le signataire n'est ni administrateur ni utilisateur de la version courante. */
    public static ApiException personUnknown() {
        return new ApiException(422, "API_PERSON_UNKNOWN");
    }

    public static ApiException draftUnknown() {
        return new ApiException(404, "API_DRAFT_UNKNOWN");
    }

    /** Le brouillon n'est pas dans l'état qu'il faut pour cette opération. */
    public static ApiException draftState() {
        return new ApiException(409, "API_DRAFT_STATE");
    }

    /** Une autre version a été publiée entre-temps : le brouillon figé ne suit plus la version courante. */
    public static ApiException draftObsolete() {
        return new ApiException(409, "API_DRAFT_OBSOLETE");
    }

    public static ApiException transactionUnknown() {
        return new ApiException(404, "API_TRANSACTION_UNKNOWN");
    }

    /** La transaction n'est pas dans l'état qu'il faut pour cette opération. */
    public static ApiException transactionState() {
        return new ApiException(409, "API_TRANSACTION_STATE");
    }

    public static ApiException transactionExists() {
        return new ApiException(409, "API_TRANSACTION_EXISTS");
    }

    public static ApiException gatewayUnavailable(Throwable cause) {
        return new ApiException(503, "API_GATEWAY_UNAVAILABLE", cause);
    }
}
