package io.flowwallet.custody.protocol.objects;

/**
 * Champs communs à tous les contenus signés.
 *
 * @param typ type de l'objet
 * @param id identifiant aléatoire de l'objet
 * @param signer identifiant de la personne qui signe
 * @param iat date de création, en secondes depuis le 1er janvier 1970
 */
public record ObjectHeader(String typ, String id, String signer, long iat) {
}
