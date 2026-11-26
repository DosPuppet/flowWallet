/**
 * Ce que la passerelle de signature et le serveur de workflows ont en commun, et rien qui touche
 * au HSM ou à la blockchain : la base PostgreSQL locale, la lecture stricte des corps de requête,
 * la traduction des refus en réponses HTTP, la comparaison des jetons.
 */
package io.flowwallet.support;
