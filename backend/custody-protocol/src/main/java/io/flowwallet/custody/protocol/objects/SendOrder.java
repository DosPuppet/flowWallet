package io.flowwallet.custody.protocol.objects;

import java.util.List;

/**
 * Ordre d'envoi ({@code custody.send-order}).
 *
 * @param intent empreinte de l'intention
 * @param validations empreintes triées des validations de la dernière étape
 * @param exp expiration
 */
public record SendOrder(ObjectHeader header, String hash, String intent, List<String> validations, long exp) implements SignedObject {
    public SendOrder {
        validations = List.copyOf(validations);
    }
}
