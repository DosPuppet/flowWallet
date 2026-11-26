package io.flowwallet.hsm.api;

/**
 * Ce que la passerelle de signature attend d'un HSM.
 *
 * <p>Trois opérations seulement : créer une clé, lire une clé publique, signer un condensat.
 * Il n'existe volontairement ni export, ni import, ni suppression de clé. Le HSM ne vérifie
 * aucune règle : c'est le rôle de la passerelle, avant l'appel.
 *
 * <p>Le prototype branche ici le HSM simulé ; un connecteur Thales Luna pourra le remplacer
 * sans toucher au reste de la passerelle.
 *
 * <p>Toute opération refusée lève une {@link HsmException}, qui dit pourquoi.
 */
public interface HsmClient {

    /**
     * Crée une paire de clés secp256k1 dans le HSM.
     *
     * @return la référence opaque de la clé, à inscrire dans la configuration du compte
     */
    String createKey();

    /**
     * Lit la clé publique d'une clé du HSM.
     *
     * @param keyRef référence rendue par {@link #createKey()}
     * @return le point public non compressé, 65 octets ({@code 0x04 || X || Y})
     * @throws HsmException {@code KEY_UNKNOWN} si la référence ne désigne aucune clé
     */
    byte[] publicKey(String keyRef);

    /**
     * Signe un condensat de 32 octets (ECDSA secp256k1).
     *
     * <p>Le HSM rend la signature telle qu'il la produit : la forme basse de {@code s} et
     * l'indice de récupération sont calculés par la passerelle.
     *
     * @param keyRef référence de la clé
     * @param digest condensat de 32 octets, déjà calculé par l'appelant
     * @return la signature brute, 64 octets ({@code r || s}, 32 octets chacun, gros-boutiste)
     * @throws HsmException {@code KEY_UNKNOWN} ou {@code DIGEST_INVALID}
     */
    byte[] signDigest(String keyRef, byte[] digest);
}
