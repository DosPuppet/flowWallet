/**
 * Vérification, dans le navigateur, des objets signés que rend le serveur de workflows.
 *
 * Le serveur n'est pas de confiance : avant d'afficher qu'une personne a validé, l'application
 * vérifie elle-même la signature avec les clés que la configuration (lue auprès de la
 * passerelle) inscrit pour cette personne.
 */
import { decodeBase64Url } from '../crypto/base64url';
import { openEnvelope, parseEnvelope, verifyEnvelope } from '../crypto/envelope';
import { ProtocolError } from '../crypto/errors';
import { KeyEntry, kidOf } from '../crypto/keys';
import { ConfigContent, EnrolmentContent, SignedContent } from './objects';

/** Un objet signé, lu et vérifié (ou non). */
export interface CheckedObject<T extends SignedContent> {
  content: T;
  /** Empreinte du contenu : c'est par elle que les autres objets le citent. */
  hash: string;
  /** Texte exact du contenu signé. */
  text: string;
  /** Vrai si les signatures sont celles des clés inscrites pour le signataire. */
  verified: boolean;
  /** Code du refus, si la vérification a échoué. */
  error: string | null;
}

/** Clés inscrites pour une personne dans une version de configuration. */
export function keysOf(config: ConfigContent, personId: string): KeyEntry[] {
  const person = [...config.admins, ...config.users].find((candidate) => candidate.id === personId);
  return person ? person.keys : [];
}

/**
 * Lit une enveloppe (base64url) et vérifie ses signatures contre une version de configuration.
 *
 * L'objet est rendu même si la vérification échoue, pour pouvoir le montrer comme douteux.
 *
 * @throws ProtocolError si l'enveloppe est illisible
 */
export async function checkSigned<T extends SignedContent>(
  envelope: string,
  config: ConfigContent,
  expectedTyp: string,
): Promise<CheckedObject<T>> {
  const parsed = await parseEnvelope(decodeBase64Url(envelope));
  let error: string | null = null;
  try {
    await verifyEnvelope(parsed, keysOf(config, parsed.signer), expectedTyp);
  } catch (failure) {
    error = failure instanceof ProtocolError ? failure.code : 'ENV_SIG_INVALID';
  }
  return {
    content: parsed.payload as unknown as T,
    hash: parsed.contentHash,
    text: new TextDecoder().decode(parsed.payloadBytes),
    verified: error === null,
    error,
  };
}

/** Ce qu'une demande d'enrôlement établit, une fois relue ici. */
export interface CheckedEnrolment {
  personId: string;
  keys: KeyEntry[];
  /** Identifiant de chaque clé, calculé ici : c'est lui que l'administrateur compare avec la personne. */
  keyIds: string[];
}

/**
 * Relit une demande d'enrôlement (base64url) sans rien croire de ce que le serveur en dit.
 *
 * La demande est signée par les clés qu'elle présente : la vérifier prouve que son auteur les
 * détient. Les identifiants de clé sont recalculés à partir des clés elles-mêmes, pour qu'un
 * serveur ne puisse pas afficher l'identifiant d'une clé et en faire inscrire une autre.
 *
 * @throws ProtocolError si l'enveloppe est illisible ou n'est pas signée par ses propres clés
 */
export async function readEnrolment(envelope: string): Promise<CheckedEnrolment> {
  const parsed = await parseEnvelope(decodeBase64Url(envelope));
  const keys = (parsed.payload as unknown as EnrolmentContent).keys;
  if (!Array.isArray(keys) || keys.length === 0) {
    throw new ProtocolError('ENV_PAYLOAD_FIELDS');
  }
  await openEnvelope(decodeBase64Url(envelope), keys, 'custody.enrolment');
  return {
    personId: parsed.signer,
    keys,
    keyIds: await Promise.all(keys.map((key) => kidOf(key.pub))),
  };
}
