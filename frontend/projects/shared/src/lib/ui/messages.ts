/**
 * Libellés français de l'interface : états et codes de refus.
 *
 * Un code sans libellé est affiché tel quel : mieux vaut un code exact qu'un message vague.
 */
import { ApiError, TransactionState } from '../api/api-client';
import { ProtocolError } from '../crypto/errors';

const STATES: Record<TransactionState, string> = {
  AWAITING_VALIDATION: 'En attente de validation',
  READY_TO_SEND: 'Validée, prête à envoyer',
  SENDING: 'Envoi en cours',
  SENT: 'Envoyée',
  CONFIRMED: 'Confirmée',
  FAILED: 'Échec',
  REJECTED: 'Rejetée',
  CANCELLED: 'Annulée',
  EXPIRED: 'Expirée',
};

const CODES: Record<string, string> = {
  KEYFILE_DECRYPT: 'Mot de passe incorrect, ou fichier de clé altéré.',
  KEYFILE_MALFORMED: "Ce fichier n'est pas un fichier de clé.",
  KEYFILE_WEAK_KDF: 'Ce fichier de clé est trop faiblement protégé.',
  KEYFILE_KEY_MISMATCH: 'Ce fichier de clé est incohérent.',
  NO_LOCAL_KEY: "Aucune clé n'est rangée dans ce navigateur.",
  API_UNREACHABLE: 'Le serveur de workflows ne répond pas.',
  GW_UNREACHABLE: 'La passerelle ne répond pas.',
  API_UNAUTHORIZED: 'Votre session est terminée : reconnectez-vous.',
  API_FORBIDDEN: 'Votre rôle ne permet pas cette opération.',
  API_SIGNER_MISMATCH: "Cet objet n'est pas signé par la personne connectée.",
  API_NOT_INITIALIZED: "Le système n'est pas encore initialisé.",
  API_BOOTSTRAP_CODE: "Code d'initialisation incorrect.",
  API_INVITATION_INVALID:
    "Code d'invitation inconnu, déjà utilisé, ou destiné à une autre personne.",
  API_CHALLENGE_INVALID: 'Le défi de connexion a expiré : réessayez.',
  API_LOGIN_AUDIENCE: "La connexion n'est pas destinée à ce serveur.",
  API_PERSON_UNKNOWN:
    "Votre clé n'est pas encore inscrite dans la configuration : un administrateur doit l'y ajouter.",
  ENV_KEY_UNKNOWN: "Cette clé n'est pas celle qui est inscrite pour cette personne.",
  API_TRANSACTION_STATE: "La transaction n'est plus dans l'état qui permet cette opération.",
  API_DRAFT_STATE: "Le brouillon n'est plus dans l'état qui permet cette opération.",
  API_DRAFT_OBSOLETE: 'Une autre version a été publiée entre-temps : ce brouillon est à refaire.',
  API_GATEWAY_UNAVAILABLE: 'La passerelle ne répond pas.',
  GW_EXECUTION_PENDING:
    'Une autre transaction de ce compte est en cours : réessayez dans un instant.',
  GW_FEE_ABOVE_CAP:
    'Les frais du réseau dépassent le plafond de la configuration : réessayez plus tard.',
  GW_INSUFFICIENT_BALANCE: 'Le solde du compte ne couvre pas le montant et les frais.',
  CFG_ANCHOR_MISMATCH:
    "L'empreinte de cette version n'est pas l'ancre inscrite dans la passerelle.",
  CFG_ADMIN_IN_GROUP: 'Un administrateur ne peut pas figurer dans un groupe.',
  CFG_KEY_SHARED: 'Une même clé ne peut pas servir à deux personnes.',
  CFG_DUPLICATE_ID: 'Deux éléments portent le même identifiant.',
  CFG_UNKNOWN_REFERENCE: "Un élément en cite un autre qui n'existe pas.",
  CFG_WORKFLOW_UNSATISFIABLE:
    'Un workflow ne peut pas être déroulé par des personnes toutes distinctes.',
  CFG_ADMIN_QUORUM: "Le quorum dépasse le nombre d'administrateurs.",
  CFG_QUORUM_NOT_MET: 'Il manque des approbations.',
  CFG_APPROVAL_DUPLICATE: 'Vous avez déjà approuvé cette version.',
  TX_CREATOR_NOT_INITIATOR: "Vous n'êtes pas initiateur pour ce compte.",
  TX_VALIDATOR_NOT_IN_GROUP: "Vous n'êtes pas valideur de cette étape.",
  TX_INTENT_EXPIRED: 'La transaction est expirée.',
  TX_ACCOUNT_INACTIVE: 'Ce compte est inactif.',
  OBJ_FIELD_FORMAT: "Une valeur n'a pas le format attendu.",
};

/** Libellé français d'un état de transaction. */
export function stateLabel(state: TransactionState, step?: number, steps?: number): string {
  return state === 'AWAITING_VALIDATION' && step && steps
    ? `${STATES[state]} (étape ${step}/${steps})`
    : STATES[state];
}

/** Message à afficher pour un refus : le libellé du code s'il existe, sinon le code. */
export function describeError(error: unknown): string {
  const code = error instanceof ApiError || error instanceof ProtocolError ? error.code : null;
  if (code) {
    return CODES[code] ? `${CODES[code]} (${code})` : `Refusé : ${code}`;
  }
  return error instanceof Error ? error.message : String(error);
}
