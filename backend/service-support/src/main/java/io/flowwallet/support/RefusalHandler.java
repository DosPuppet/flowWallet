package io.flowwallet.support;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.flowwallet.custody.protocol.ProtocolException;

/**
 * Traduit les refus en réponses : un statut et un corps {@code {"error":"CODE"}}, rien de plus.
 *
 * <p>Un refus du protocole ou d'une règle donne 422 : la requête était lisible, c'est son contenu
 * qui est refusé.
 */
@RestControllerAdvice
public class RefusalHandler {

    /** Statut d'un refus du protocole ou d'une règle. */
    public static final int UNPROCESSABLE = 422;

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, String>> refused(ApiException refusal) {
        return ResponseEntity.status(refusal.status()).body(Map.of("error", refusal.code()));
    }

    @ExceptionHandler(ProtocolException.class)
    ResponseEntity<Map<String, String>> refused(ProtocolException refusal) {
        return ResponseEntity.status(UNPROCESSABLE).body(Map.of("error", refusal.code().name()));
    }
}
