package io.flowwallet.custody.protocol;

/** L'entrée n'est pas du JSON strict au sens de docs/PROTOCOL.md. */
public class StrictJsonException extends Exception {

    private static final long serialVersionUID = 1L;

    public StrictJsonException(String message) {
        super(message);
    }
}
