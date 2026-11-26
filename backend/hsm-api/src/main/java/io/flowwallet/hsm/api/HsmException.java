package io.flowwallet.hsm.api;

/**
 * Refus ou panne du HSM.
 *
 * <p>Le même type sert des deux côtés du contrat : le HSM simulé le lève, et le connecteur de la
 * passerelle le relève à partir de la réponse reçue.
 */
public class HsmException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Causes de refus. Le nom est le code rendu sur le réseau, précédé de {@code HSM_}. */
    public enum Reason {
        /** L'appelant n'a pas présenté le jeton d'accès. */
        UNAUTHORIZED,
        /** La référence ne désigne aucune clé. */
        KEY_UNKNOWN,
        /** Le condensat n'est pas fait de 32 octets. */
        DIGEST_INVALID,
        /** La requête est mal formée. */
        REQUEST_INVALID,
        /** Le HSM ne répond pas, ou n'a pas pu mener l'opération à bien. */
        UNAVAILABLE
    }

    private final Reason reason;

    public HsmException(Reason reason) {
        this(reason, null);
    }

    public HsmException(Reason reason, Throwable cause) {
        super("HSM_" + reason.name(), cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    /** Le code tel qu'il figure dans les réponses et dans le journal, par exemple {@code HSM_KEY_UNKNOWN}. */
    public String code() {
        return "HSM_" + reason.name();
    }
}
