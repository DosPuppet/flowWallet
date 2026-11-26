package io.flowwallet.custody.protocol.objects;

import java.util.List;

/**
 * Validation ou rejet d'une étape ({@code custody.validation}).
 *
 * @param intent empreinte de l'intention
 * @param step numéro de l'étape, à partir de 1
 * @param decision validation ou rejet
 * @param prev empreintes triées des validations de l'étape précédente ; vide à l'étape 1
 * @param comment commentaire facultatif, ou {@code null}
 */
public record Validation(ObjectHeader header, String hash, String intent, int step, Decision decision, List<String> prev, String comment)
        implements SignedObject {

    /** Décision d'un valideur. */
    public enum Decision {
        APPROVE,
        REJECT
    }

    public Validation {
        prev = List.copyOf(prev);
    }
}
