package io.flowwallet.custody.protocol.objects;

/**
 * Réponse au défi de connexion ({@code custody.login}).
 *
 * @param aud adresse du serveur auquel la connexion est destinée
 * @param challenge défi rendu par le serveur
 * @param exp expiration
 */
public record Login(ObjectHeader header, String hash, String aud, String challenge, long exp) implements SignedObject {
}
