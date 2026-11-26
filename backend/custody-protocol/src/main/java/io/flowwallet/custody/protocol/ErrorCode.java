package io.flowwallet.custody.protocol;

/**
 * Codes de refus du protocole (docs/PROTOCOL.md, section « Codes de refus »).
 *
 * <p>Chaque cause de refus a son propre code ; les implémentations TypeScript et Python rendent
 * les mêmes noms pour les mêmes vecteurs de test.
 */
public enum ErrorCode {
    /** L'enveloppe dépasse la taille maximale. */
    ENV_TOO_LARGE,
    /** L'enveloppe n'est pas du JSON strict, ou n'a pas exactement les membres attendus. */
    ENV_MALFORMED,
    /** Une valeur base64url est mal formée ou non canonique. */
    ENV_BASE64,
    /** Le contenu n'est pas un objet JSON strict. */
    ENV_PAYLOAD_JSON,
    /** Un champ commun du contenu (typ, v, id, signer, iat) manque ou est mal formé. */
    ENV_PAYLOAD_FIELDS,
    /** Un en-tête protégé est mal formé. */
    ENV_HEADER,
    /** Algorithme de signature inconnu. */
    ENV_ALG,
    /** Le type de l'en-tête protégé n'est pas celui du contenu. */
    ENV_TYPE_MISMATCH,
    /** Deux signatures de la même clé. */
    ENV_SIG_DUPLICATE,
    /** L'objet n'est pas du type attendu par l'appelant. */
    ENV_TYPE_UNEXPECTED,
    /** Une clé publique fournie pour la vérification est mal formée. */
    ENV_KEY_INVALID,
    /** Une signature vient d'une clé qui n'est pas inscrite pour le signataire. */
    ENV_KEY_UNKNOWN,
    /** L'algorithme de l'en-tête n'est pas celui de la clé inscrite. */
    ENV_ALG_MISMATCH,
    /** Une clé inscrite pour le signataire n'a pas signé. */
    ENV_KEY_MISSING,
    /** Une signature est fausse. */
    ENV_SIG_INVALID
}
