package io.flowwallet.custody.protocol;

/**
 * Codes de refus du protocole (docs/PROTOCOL.md, section « Codes de refus »).
 *
 * <p>Chaque cause de refus a son propre code. Les codes {@code ENV_*} sont rendus à l'identique
 * par les implémentations TypeScript et Python ; les codes {@code OBJ_*}, {@code CFG_*} et
 * {@code TX_*} sont ceux des règles, codées en Java seulement et éprouvées par des vecteurs
 * construits en Python.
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
    ENV_SIG_INVALID,

    // --- Forme des objets (docs/PROTOCOL.md, section 6) ---

    /** Type d'objet inconnu. */
    OBJ_UNKNOWN_TYPE,
    /** Un champ obligatoire manque. */
    OBJ_MISSING_FIELD,
    /** Un champ n'est pas prévu pour ce type d'objet. */
    OBJ_UNKNOWN_FIELD,
    /** Un champ n'a pas le type ou le format attendu. */
    OBJ_FIELD_FORMAT,

    // --- Chaîne de configuration (section 7.1) ---

    /** L'empreinte de la version initiale n'est pas l'ancre de confiance. */
    CFG_ANCHOR_MISMATCH,
    /** La version initiale n'a pas le numéro 0 ou cite une version précédente. */
    CFG_INITIAL_FORM,
    /** La version initiale contient un compte ou un workflow. */
    CFG_INITIAL_NOT_EMPTY,
    /** Le numéro d'ordre n'est pas celui de la version précédente plus un. */
    CFG_SEQ,
    /** La version ne cite pas l'empreinte de la version courante. */
    CFG_PREV_MISMATCH,
    /** L'auteur de la version n'est pas un administrateur de la version précédente. */
    CFG_AUTHOR_NOT_ADMIN,
    /** Une approbation cite une autre version. */
    CFG_APPROVAL_WRONG_CONFIG,
    /** Une approbation cite un autre numéro d'ordre. */
    CFG_APPROVAL_WRONG_SEQ,
    /** Une approbation n'est pas signée par un administrateur de la version précédente. */
    CFG_APPROVAL_NOT_ADMIN,
    /** Deux approbations du même administrateur. */
    CFG_APPROVAL_DUPLICATE,
    /** Trop peu d'approbations. */
    CFG_QUORUM_NOT_MET,

    // --- Règles de publication d'une version (section 7.1) ---

    /** Deux éléments de même nature ont le même identifiant, ou une personne est inscrite deux fois. */
    CFG_DUPLICATE_ID,
    /** Une clé publique inscrite n'est pas un point de la courbe. */
    CFG_KEY_INVALID,
    /** La même clé figure deux fois chez une personne. */
    CFG_KEY_REPEATED,
    /** La même clé sert à deux personnes. */
    CFG_KEY_SHARED,
    /** Le quorum des administrateurs dépasse leur nombre. */
    CFG_ADMIN_QUORUM,
    /** Un administrateur figure dans un groupe. */
    CFG_ADMIN_IN_GROUP,
    /** Une référence (membre, groupe, réseau, compte) ne mène nulle part. */
    CFG_UNKNOWN_REFERENCE,
    /** Le plafond du pourboire dépasse le plafond du prix du gaz. */
    CFG_FEE_CAPS,
    /** Deux comptes ont la même adresse sur le même réseau, ou la même clé du HSM. */
    CFG_ACCOUNT_DUPLICATE,
    /** Deux workflows pour le même compte et le même type d'intention. */
    CFG_WORKFLOW_DUPLICATE,
    /** Le workflow ne peut pas être déroulé par des personnes toutes distinctes. */
    CFG_WORKFLOW_UNSATISFIABLE,

    // --- Transaction (section 7.2) ---

    /** L'intention cite une version qui n'est pas dans la chaîne. */
    TX_CONFIG_UNKNOWN,
    /** Le signataire n'est pas un utilisateur de la version citée. */
    TX_SIGNER_UNKNOWN,
    /** Le compte n'existe pas dans la version citée. */
    TX_ACCOUNT_UNKNOWN,
    /** Aucun workflow pour ce compte et ce type d'intention. */
    TX_NO_WORKFLOW,
    /** Le réseau de l'intention n'est pas celui du compte. */
    TX_NETWORK_MISMATCH,
    /** Le créateur n'est pas membre du groupe initiateur. */
    TX_CREATOR_NOT_INITIATOR,
    /** Le compte est inactif. */
    TX_ACCOUNT_INACTIVE,
    /** L'intention est datée dans le futur. */
    TX_INTENT_NOT_YET_VALID,
    /** La durée de vie de l'intention dépasse le maximum, ou n'est pas positive. */
    TX_INTENT_LIFETIME,
    /** L'intention est expirée. */
    TX_INTENT_EXPIRED,
    /** Une validation cite une autre intention. */
    TX_VALIDATION_WRONG_INTENT,
    /** Une validation porte sur une étape qui n'existe pas. */
    TX_STEP_UNKNOWN,
    /** Une validation porte sur une étape qui n'est pas l'étape en cours. */
    TX_STEP_NOT_CURRENT,
    /** Le valideur n'est pas membre du groupe de l'étape. */
    TX_VALIDATOR_NOT_IN_GROUP,
    /** La même validation figure deux fois. */
    TX_VALIDATION_DUPLICATE,
    /** La transaction porte un rejet signé. */
    TX_REJECTED,
    /** Une étape n'a pas son quorum. */
    TX_QUORUM_NOT_MET,
    /** Une étape a plus de validations que son quorum. */
    TX_QUORUM_EXCEEDED,
    /** Une validation ne cite pas exactement les validations de l'étape précédente. */
    TX_STEP_ORDER,
    /** Toutes les étapes sont déjà validées. */
    TX_ALREADY_VALIDATED,
    /** L'ordre d'envoi cite une autre intention. */
    TX_SEND_ORDER_WRONG_INTENT,
    /** L'ordre d'envoi ne cite pas exactement les validations de la dernière étape. */
    TX_SEND_ORDER_WRONG_VALIDATIONS,
    /** L'expéditeur n'est pas membre du groupe d'envoi. */
    TX_SENDER_NOT_IN_GROUP,
    /** L'ordre d'envoi est expiré. */
    TX_SEND_ORDER_EXPIRED,
    /** Le créateur valide sa propre transaction. */
    TX_CREATOR_VALIDATES,
    /** Le créateur envoie sa propre transaction. */
    TX_CREATOR_SENDS,
    /** Une même personne agit deux fois sur la transaction. */
    TX_PERSON_REPEATED,
    /** Une même clé sert à deux signataires de la transaction. */
    TX_KEY_REPEATED,
    /** L'annulation cite une autre intention. */
    TX_CANCEL_WRONG_INTENT,
    /** L'annulation n'est pas signée par le créateur. */
    TX_CANCEL_NOT_CREATOR,
    /** Le compte a changé dans la version courante. */
    TX_CONFIG_CHANGED_ACCOUNT,
    /** Le réseau du compte a changé dans la version courante. */
    TX_CONFIG_CHANGED_NETWORK,
    /** Le workflow a changé dans la version courante. */
    TX_CONFIG_CHANGED_WORKFLOW,
    /** Un groupe concerné a changé dans la version courante. */
    TX_CONFIG_CHANGED_GROUP,
    /** Un signataire a été retiré dans la version courante. */
    TX_CONFIG_CHANGED_USER,
    /** Les clés d'un signataire ont changé dans la version courante. */
    TX_CONFIG_CHANGED_KEY
}
