package io.flowwallet.custody.protocol.objects;

/**
 * Approbation d'une version de configuration ({@code custody.config-approval}).
 *
 * @param config empreinte de la version approuvée
 * @param seq numéro d'ordre de la version approuvée
 */
public record ConfigApproval(ObjectHeader header, String hash, String config, long seq) implements SignedObject {
}
