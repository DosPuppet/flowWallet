package io.flowwallet.support;

/**
 * Refus d'une requête, avec le statut HTTP et le code rendus à l'appelant.
 *
 * <p>Les refus du protocole ({@code ProtocolException}) n'ont pas besoin de passer par ce type :
 * {@link RefusalHandler} les traduit directement.
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;

    public ApiException(int status, String code) {
        this(status, code, null);
    }

    public ApiException(int status, String code, Throwable cause) {
        super(code, cause);
        this.status = status;
        this.code = code;
    }

    /** Statut HTTP. */
    public int status() {
        return status;
    }

    /** Code de refus, tel qu'il figure dans la réponse et dans le journal. */
    public String code() {
        return code;
    }
}
