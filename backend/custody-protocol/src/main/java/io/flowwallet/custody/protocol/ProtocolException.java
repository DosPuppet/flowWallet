package io.flowwallet.custody.protocol;

/** Refus d'un objet du protocole, avec son code. */
public class ProtocolException extends Exception {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;

    public ProtocolException(ErrorCode code) {
        this(code, null, null);
    }

    public ProtocolException(ErrorCode code, String detail) {
        this(code, detail, null);
    }

    public ProtocolException(ErrorCode code, String detail, Throwable cause) {
        super(detail == null ? code.name() : code.name() + ": " + detail, cause);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
