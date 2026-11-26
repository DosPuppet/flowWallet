package io.flowwallet.custody.protocol.objects;

/**
 * Annulation d'une transaction par son créateur ({@code custody.cancellation}).
 *
 * @param intent empreinte de l'intention annulée
 * @param comment commentaire facultatif, ou {@code null}
 */
public record Cancellation(ObjectHeader header, String hash, String intent, String comment) implements SignedObject {
}
