/**
 * Enveloppe signée : JWS en sérialisation JSON générale (RFC 7515 §7.2.1), ES256.
 *
 * La vérification n'utilise que `crypto.subtle` : aucune bibliothèque JOSE dans l'application.
 * Les contrôles suivent l'ordre fixé par docs/PROTOCOL.md, pour que chaque enveloppe refusée le
 * soit avec le même code qu'en Java et en Python.
 */
import { decodeBase64Url, encodeBase64Url } from './base64url';
import { Bytes, sha256Hex, utf8 } from './bytes';
import { ProtocolError } from './errors';
import { ES256_SIGNATURE, importEs256PublicKey, KeyEntry, kidOf } from './keys';
import { Signer, SignatureEntryJson } from './signer';
import {
  isJsonObject,
  JsonObject,
  JsonValue,
  parseStrictJson,
  StrictJsonError,
} from './strict-json';

/** Taille maximale d'une enveloppe, en octets. */
export const MAX_ENVELOPE_BYTES = 1_048_576;

/** Nombre maximal de signatures dans une enveloppe. */
export const MAX_SIGNATURES = 4;

/** Algorithmes de signature admis. */
export const SUPPORTED_ALGS: readonly string[] = ['ES256'];

const TYP = /^custody\.[a-z][a-z0-9-]{0,39}$/;
const ID = /^[A-Za-z0-9_-]{22}$/;
const SIGNER = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const KID = /^[0-9a-f]{64}$/;

/** Une signature d'une enveloppe lue. */
export interface SignatureEntry {
  alg: string;
  kid: string;
  /** En-tête protégé en base64url, tel qu'il a été signé. */
  protectedB64: string;
  signature: Bytes;
}

/**
 * Enveloppe lue et contrôlée dans sa forme ; les signatures restent à vérifier.
 *
 * Les octets du contenu sont gardés tels qu'ils ont été signés : ce sont eux que l'on affiche
 * et dont on calcule l'empreinte.
 */
export interface Envelope {
  payloadB64: string;
  payloadBytes: Bytes;
  payload: JsonObject;
  typ: string;
  signer: string;
  /** Empreinte par laquelle les autres objets citent celui-ci : SHA-256 du contenu. */
  contentHash: string;
  signatures: SignatureEntry[];
}

function hasExactly(object: JsonObject, names: string[]): boolean {
  const keys = Object.keys(object);
  return keys.length === names.length && names.every((name) => name in object);
}

function decode(text: string): Bytes {
  try {
    return decodeBase64Url(text);
  } catch {
    throw new ProtocolError('ENV_BASE64');
  }
}

function parseObject(data: Bytes): JsonObject {
  const value = parseStrictJson(data);
  if (!isJsonObject(value)) {
    throw new StrictJsonError('un objet est attendu');
  }
  return value;
}

function isNonNegativeInteger(value: JsonValue | undefined): value is number {
  return typeof value === 'number' && value >= 0;
}

/** Lit une enveloppe et contrôle sa forme. */
export async function parseEnvelope(data: Bytes): Promise<Envelope> {
  if (data.length > MAX_ENVELOPE_BYTES) {
    throw new ProtocolError('ENV_TOO_LARGE');
  }

  // 1. Forme de l'enveloppe
  let env: JsonObject;
  try {
    env = parseObject(data);
  } catch (error) {
    throw new ProtocolError('ENV_MALFORMED', (error as Error).message);
  }
  const payloadB64 = env['payload'];
  const entries = env['signatures'];
  if (
    !hasExactly(env, ['payload', 'signatures']) ||
    typeof payloadB64 !== 'string' ||
    !Array.isArray(entries) ||
    entries.length < 1 ||
    entries.length > MAX_SIGNATURES
  ) {
    throw new ProtocolError('ENV_MALFORMED', "membres de l'enveloppe");
  }
  const rawEntries: SignatureEntryJson[] = [];
  for (const entry of entries) {
    if (!isJsonObject(entry) || !hasExactly(entry, ['protected', 'signature'])) {
      throw new ProtocolError('ENV_MALFORMED', 'entrée de signature');
    }
    const protectedB64 = entry['protected'];
    const signature = entry['signature'];
    if (typeof protectedB64 !== 'string' || typeof signature !== 'string') {
      throw new ProtocolError('ENV_MALFORMED', 'entrée de signature');
    }
    rawEntries.push({ protected: protectedB64, signature });
  }

  // 2. Base64url
  const payloadBytes = decode(payloadB64);
  const decoded = rawEntries.map((entry) => ({
    header: decode(entry.protected),
    signature: decode(entry.signature),
  }));

  // 3. Contenu
  let payload: JsonObject;
  try {
    payload = parseObject(payloadBytes);
  } catch (error) {
    throw new ProtocolError('ENV_PAYLOAD_JSON', (error as Error).message);
  }
  const typ = payload['typ'];
  const id = payload['id'];
  const signer = payload['signer'];
  if (
    typeof typ !== 'string' ||
    !TYP.test(typ) ||
    payload['v'] !== 1 ||
    typeof id !== 'string' ||
    !ID.test(id) ||
    !isCanonicalBase64Url(id) ||
    typeof signer !== 'string' ||
    !SIGNER.test(signer) ||
    !isNonNegativeInteger(payload['iat'])
  ) {
    throw new ProtocolError('ENV_PAYLOAD_FIELDS');
  }

  // 4. En-têtes protégés
  const signatures: SignatureEntry[] = [];
  for (let i = 0; i < rawEntries.length; i++) {
    let header: JsonObject;
    try {
      header = parseObject(decoded[i].header);
    } catch (error) {
      throw new ProtocolError('ENV_HEADER', (error as Error).message);
    }
    const alg = header['alg'];
    const kid = header['kid'];
    const headerTyp = header['typ'];
    if (
      !hasExactly(header, ['alg', 'kid', 'typ']) ||
      typeof alg !== 'string' ||
      typeof kid !== 'string' ||
      typeof headerTyp !== 'string' ||
      !KID.test(kid)
    ) {
      throw new ProtocolError('ENV_HEADER');
    }
    if (!SUPPORTED_ALGS.includes(alg)) {
      throw new ProtocolError('ENV_ALG', alg);
    }
    if (headerTyp !== typ) {
      throw new ProtocolError('ENV_TYPE_MISMATCH');
    }
    signatures.push({
      alg,
      kid,
      protectedB64: rawEntries[i].protected,
      signature: decoded[i].signature,
    });
  }

  // 5. Une clé ne signe qu'une fois
  if (new Set(signatures.map((signature) => signature.kid)).size !== signatures.length) {
    throw new ProtocolError('ENV_SIG_DUPLICATE');
  }

  return {
    payloadB64,
    payloadBytes,
    payload,
    typ,
    signer,
    contentHash: await sha256Hex(payloadBytes),
    signatures,
  };
}

function isCanonicalBase64Url(text: string): boolean {
  try {
    decodeBase64Url(text);
    return true;
  } catch {
    return false;
  }
}

/**
 * Vérifie les signatures d'une enveloppe déjà lue.
 *
 * Règle « un objet, un signataire » : `keys` est la liste des clés inscrites pour le signataire ;
 * chacune doit avoir signé, et aucune autre clé ne doit avoir signé.
 *
 * @param expectedTyp type attendu ; omis, le type n'est pas contrôlé
 */
export async function verifyEnvelope(
  envelope: Envelope,
  keys: KeyEntry[],
  expectedTyp?: string,
): Promise<void> {
  if (expectedTyp !== undefined && envelope.typ !== expectedTyp) {
    throw new ProtocolError('ENV_TYPE_UNEXPECTED');
  }

  const registered = new Map<string, { alg: string; key: CryptoKey }>();
  for (const entry of keys) {
    try {
      registered.set(await kidOf(entry.pub), {
        alg: entry.alg,
        key: await importEs256PublicKey(entry.pub),
      });
    } catch (error) {
      throw new ProtocolError('ENV_KEY_INVALID', (error as Error).message);
    }
  }

  const signed = new Set<string>();
  for (const signature of envelope.signatures) {
    const key = registered.get(signature.kid);
    if (key === undefined) {
      throw new ProtocolError('ENV_KEY_UNKNOWN', signature.kid);
    }
    if (key.alg !== signature.alg) {
      throw new ProtocolError('ENV_ALG_MISMATCH');
    }
    signed.add(signature.kid);
  }
  for (const kid of registered.keys()) {
    if (!signed.has(kid)) {
      throw new ProtocolError('ENV_KEY_MISSING');
    }
  }

  for (const signature of envelope.signatures) {
    const key = registered.get(signature.kid)!.key;
    // Entrée de signature JWS : ASCII(en-tête protégé) || '.' || ASCII(contenu), en base64url.
    const signingInput = utf8(`${signature.protectedB64}.${envelope.payloadB64}`);
    const valid =
      signature.signature.length === 64 &&
      (await crypto.subtle.verify(ES256_SIGNATURE, key, signature.signature, signingInput));
    if (!valid) {
      throw new ProtocolError('ENV_SIG_INVALID');
    }
  }
}

/** Lit puis vérifie : la forme la plus courante. */
export async function openEnvelope(
  data: Bytes,
  keys: KeyEntry[],
  expectedTyp?: string,
): Promise<Envelope> {
  const envelope = await parseEnvelope(data);
  await verifyEnvelope(envelope, keys, expectedTyp);
  return envelope;
}

/**
 * Signe les octets exacts d'un contenu et rend le texte de l'enveloppe.
 *
 * @param payloadBytes octets du contenu, tels qu'ils ont été montrés à la personne
 * @param signers un `Signer` par clé inscrite pour le signataire
 */
export async function signEnvelope(payloadBytes: Bytes, signers: Signer[]): Promise<Bytes> {
  const typ = parseObject(payloadBytes)['typ'];
  if (typeof typ !== 'string') {
    throw new ProtocolError('ENV_PAYLOAD_FIELDS');
  }
  const payloadB64 = encodeBase64Url(payloadBytes);
  const signatures: SignatureEntryJson[] = [];
  for (const signer of signers) {
    signatures.push(await signer.sign(payloadB64, typ));
  }
  return utf8(JSON.stringify({ payload: payloadB64, signatures }));
}
