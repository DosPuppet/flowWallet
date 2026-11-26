/**
 * Protocole des objets signés : enveloppe JWS, lecture JSON stricte, empreintes.
 *
 * <p>La spécification fait foi dans {@code docs/PROTOCOL.md} ; les vecteurs de test communs à
 * Java, TypeScript et Python sont dans {@code protocol/vectors/}.
 *
 * <p>La vérification des signatures n'utilise que le JDK ({@code java.security}) : aucune
 * bibliothèque JOSE dans le code de production.
 */
package io.flowwallet.custody.protocol;
