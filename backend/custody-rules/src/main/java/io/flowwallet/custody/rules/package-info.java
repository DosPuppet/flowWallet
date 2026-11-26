/**
 * Règles de conservation (docs/PROTOCOL.md, section 7) : chaîne de configuration, règles de
 * publication d'une version, règles de workflow et vérification du dossier d'autorisation.
 *
 * <p>Ce module est partagé par le serveur de workflows, qui s'en sert pour faire avancer une
 * transaction, et par la passerelle de signature, qui revérifie tout avant de faire signer. Les
 * deux appliquent donc exactement les mêmes règles.
 *
 * <p>Tout est pur : aucune base, aucune horloge (l'instant courant est un paramètre), aucun
 * réseau. Chaque refus est une {@link io.flowwallet.custody.protocol.ProtocolException} qui porte
 * son code.
 */
package io.flowwallet.custody.rules;
