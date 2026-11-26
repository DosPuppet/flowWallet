/**
 * Contrat d'interface du HSM, partagé par le HSM simulé (qui l'implémente) et par la passerelle
 * de signature (qui l'appelle).
 *
 * <p>Le serveur de workflows ne doit jamais dépendre de ce module : une règle de construction
 * l'interdit (voir {@code workflow-server/pom.xml}).
 */
package io.flowwallet.hsm.api;
