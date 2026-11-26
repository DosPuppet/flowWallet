/**
 * Objets du protocole, lus à partir d'une enveloppe (docs/PROTOCOL.md, section 6).
 *
 * <p>{@link io.flowwallet.custody.protocol.objects.ObjectReader} contrôle la forme de chaque
 * contenu : champs obligatoires, champs inconnus refusés, types et formats. Il fait en Java ce
 * que les schémas de {@code protocol/schemas/} décrivent ; les vecteurs de
 * {@code protocol/vectors/objects.json} vérifient que les deux s'accordent.
 *
 * <p>Ces classes ne disent rien de la validité d'un objet au regard de la configuration : c'est
 * le rôle du module {@code custody-rules}.
 */
package io.flowwallet.custody.protocol.objects;
