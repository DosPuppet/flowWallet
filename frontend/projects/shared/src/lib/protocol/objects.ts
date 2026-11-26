/**
 * Types des contenus signés (docs/PROTOCOL.md, section « Objets » ; schémas dans
 * `protocol/schemas/`).
 *
 * Les empreintes (`config`, `intent`, `prev`, `validations`) sont le SHA-256 du contenu de
 * l'objet cité, en hexadécimal minuscule. Les dates sont en secondes depuis le 1er janvier 1970.
 */
import { encodeBase64Url } from '../crypto/base64url';
import { Bytes, randomBytes, utf8 } from '../crypto/bytes';
import { KeyEntry } from '../crypto/keys';

/** Champs communs à tous les contenus signés. */
export interface SignedContent {
  /** Type de l'objet, répété dans l'en-tête protégé de chaque signature. */
  typ: string;
  /** Version du format. */
  v: 1;
  /** Identifiant aléatoire : 16 octets en base64url. */
  id: string;
  /** Identifiant de la personne qui signe. */
  signer: string;
  /** Date de création. */
  iat: number;
}

/** Connexion par défi signé. */
export interface LoginContent extends SignedContent {
  typ: 'custody.login';
  /** Adresse du serveur de workflows auquel la connexion est destinée. */
  aud: string;
  /** Défi rendu par le serveur. */
  challenge: string;
  exp: number;
}

/** Demande d'enrôlement : la nouvelle clé prouve qu'elle est détenue. */
export interface EnrolmentContent extends SignedContent {
  typ: 'custody.enrolment';
  invitation: string;
  keys: KeyEntry[];
}

/** Administrateur ou utilisateur inscrit dans la configuration. */
export interface Person {
  id: string;
  name: string;
  keys: KeyEntry[];
}

export interface Group {
  id: string;
  name: string;
  /** Identifiants des utilisateurs membres. */
  members: string[];
}

export interface Network {
  id: string;
  name: string;
  chainId: number;
  /** Plafonds de frais, en wei (chaînes décimales). */
  maxFeePerGasWei: string;
  maxPriorityFeePerGasWei: string;
}

export interface Account {
  id: string;
  name: string;
  network: string;
  /** Adresse Ethereum : `0x` suivi de 40 chiffres hexadécimaux minuscules. */
  address: string;
  /** Référence de la clé dans le HSM. */
  keyRef: string;
  active: boolean;
}

export interface WorkflowStep {
  group: string;
  /** Nombre exact de validations attendues à cette étape. */
  quorum: number;
}

export interface Workflow {
  id: string;
  name: string;
  account: string;
  intentKind: string;
  initiatorGroup: string;
  steps: WorkflowStep[];
  senderGroup: string;
}

/** Une version de la configuration. */
export interface ConfigContent extends SignedContent {
  typ: 'custody.config';
  /** Numéro d'ordre : 0 pour la version initiale. */
  seq: number;
  /** Empreinte de la version précédente ; `null` pour la version initiale. */
  prev: string | null;
  adminQuorum: number;
  admins: Person[];
  users: Person[];
  groups: Group[];
  networks: Network[];
  accounts: Account[];
  workflows: Workflow[];
  /** Durée de vie maximale d'une intention, en secondes. */
  maxIntentLifetime: number;
}

/** Approbation d'une version par un administrateur de la version précédente. */
export interface ConfigApprovalContent extends SignedContent {
  typ: 'custody.config-approval';
  config: string;
  seq: number;
}

/** Paramètres d'un transfert d'ETH. */
export interface EthTransferParams {
  network: string;
  to: string;
  /** Montant en wei, chaîne décimale. */
  amountWei: string;
}

/** Intention de transaction. */
export interface IntentContent extends SignedContent {
  typ: 'custody.intent';
  /** Empreinte de la version de configuration selon laquelle l'intention est jugée. */
  config: string;
  account: string;
  kind: 'eth.transfer';
  params: EthTransferParams;
  exp: number;
}

/** Validation ou rejet d'une étape. */
export interface ValidationContent extends SignedContent {
  typ: 'custody.validation';
  intent: string;
  /** Numéro de l'étape, à partir de 1. */
  step: number;
  decision: 'approve' | 'reject';
  /** Empreintes triées des validations de l'étape précédente ; vide à la première étape. */
  prev: string[];
  comment?: string;
}

/** Ordre d'envoi. */
export interface SendOrderContent extends SignedContent {
  typ: 'custody.send-order';
  intent: string;
  /** Empreintes triées des validations de la dernière étape. */
  validations: string[];
  exp: number;
}

/**
 * Annulation d'une transaction par son créateur.
 *
 * Comme le rejet, elle est appliquée par le serveur de workflows.
 */
export interface CancellationContent extends SignedContent {
  typ: 'custody.cancellation';
  intent: string;
  comment?: string;
}

/** Identifiant aléatoire d'un objet : 16 octets en base64url. */
export function newObjectId(): string {
  return encodeBase64Url(randomBytes(16));
}

/**
 * Octets d'un contenu, tels qu'ils seront signés.
 *
 * Aucune forme canonique n'est imposée : ce sont ces octets-là qui font foi, et les
 * vérificateurs les relisent tels quels.
 */
export function encodeContent(content: SignedContent): Bytes {
  return utf8(JSON.stringify(content));
}

/** Date courante au format du protocole : secondes depuis le 1er janvier 1970. */
export function nowSeconds(): number {
  return Math.floor(Date.now() / 1000);
}
