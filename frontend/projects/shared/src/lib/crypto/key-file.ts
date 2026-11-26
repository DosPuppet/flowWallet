/**
 * Fichier de clé d'un utilisateur (docs/PROTOCOL.md, section « Fichier de clé »).
 *
 * Le fichier contient la clé privée ECDSA P-256 au format PKCS#8, chiffrée en AES-256-GCM sous
 * une clé dérivée du mot de passe par PBKDF2-HMAC-SHA256. C'est à la fois le fichier d'export
 * remis à l'utilisateur à l'enrôlement et la forme sous laquelle la clé est rangée dans le
 * navigateur : la clé en clair n'existe que le temps d'une signature.
 */
import { decodeBase64Url, encodeBase64Url } from './base64url';
import { Bytes, randomBytes, utf8 } from './bytes';
import { ProtocolError } from './errors';
import { ES256_KEY, ES256_SIGNATURE, importEs256PublicKey, KeyEntry } from './keys';
import { Signer, WebCryptoSigner } from './signer';
import { isJsonObject, JsonObject, JsonValue, parseStrictJson } from './strict-json';

export const KEYFILE_TYP = 'custody.keyfile';
export const KDF_NAME = 'PBKDF2-HMAC-SHA256';
export const CIPHER_NAME = 'AES-256-GCM';
/** Nombre minimal d'itérations PBKDF2 ; un fichier plus faible est refusé à la lecture. */
export const MIN_ITERATIONS = 600_000;
/** Nombre maximal d'itérations : au-delà, le fichier est refusé avant tout calcul. */
export const MAX_ITERATIONS = 10_000_000;
export const MAX_KEYFILE_BYTES = 8_192;

/** Résultat de la création d'une clé. */
export interface CreatedKeyFile {
  /** Texte du fichier de clé (JSON), à remettre à l'utilisateur et à ranger dans le navigateur. */
  file: Bytes;
  /** Clé publique à inscrire dans la configuration. */
  key: KeyEntry;
}

async function deriveKey(password: string, salt: Bytes, iterations: number): Promise<CryptoKey> {
  // Le mot de passe est normalisé (NFC) : « é » saisi de deux façons donne la même clé.
  const secret = utf8(password.normalize('NFC'));
  const base = await crypto.subtle.importKey('raw', secret, 'PBKDF2', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'PBKDF2', hash: 'SHA-256', salt, iterations },
    base,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt'],
  );
}

/** Les champs en clair sont liés au chiffré : on ne peut pas les échanger entre deux fichiers. */
function additionalData(alg: string, pub: string): Bytes {
  return utf8(`${KEYFILE_TYP}:1:${alg}:${pub}`);
}

/**
 * Crée une paire de clés ES256 et rend son fichier de clé chiffré.
 *
 * La clé privée n'est extractible que le temps de cet appel ; relue par {@link openKeyFile},
 * elle ne l'est plus.
 */
export async function createKeyFile(
  password: string,
  iterations = MIN_ITERATIONS,
): Promise<CreatedKeyFile> {
  const pair = await crypto.subtle.generateKey(ES256_KEY, true, ['sign', 'verify']);
  const pub = encodeBase64Url(new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey)));
  const pkcs8 = new Uint8Array(await crypto.subtle.exportKey('pkcs8', pair.privateKey));
  const salt = randomBytes(16);
  const iv = randomBytes(12);
  const ciphertext = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: additionalData('ES256', pub) },
    await deriveKey(password, salt, iterations),
    pkcs8,
  );
  pkcs8.fill(0);
  const document = {
    typ: KEYFILE_TYP,
    v: 1,
    alg: 'ES256',
    pub,
    kdf: { name: KDF_NAME, iterations, salt: encodeBase64Url(salt) },
    cipher: { name: CIPHER_NAME, iv: encodeBase64Url(iv) },
    ciphertext: encodeBase64Url(new Uint8Array(ciphertext)),
  };
  return { file: utf8(JSON.stringify(document, null, 2)), key: { alg: 'ES256', pub } };
}

function hasExactly(object: JsonObject, names: string[]): boolean {
  return Object.keys(object).length === names.length && names.every((name) => name in object);
}

function isString(value: JsonValue | undefined): value is string {
  return typeof value === 'string';
}

/**
 * Lit un fichier de clé et rend de quoi signer.
 *
 * La clé privée est importée non extractible. Lève {@link ProtocolError} avec un code
 * `KEYFILE_*` ; un mauvais mot de passe et un fichier altéré donnent le même refus.
 */
export async function openKeyFile(data: Bytes, password: string): Promise<Signer> {
  if (data.length > MAX_KEYFILE_BYTES) {
    throw new ProtocolError('KEYFILE_MALFORMED', 'fichier trop grand');
  }
  let doc: JsonValue;
  try {
    doc = parseStrictJson(data);
  } catch (error) {
    throw new ProtocolError('KEYFILE_MALFORMED', (error as Error).message);
  }

  // 1. Forme
  if (
    !isJsonObject(doc) ||
    !hasExactly(doc, ['typ', 'v', 'alg', 'pub', 'kdf', 'cipher', 'ciphertext'])
  ) {
    throw new ProtocolError('KEYFILE_MALFORMED', 'membres');
  }
  const { v, alg, pub, kdf, cipher, ciphertext } = doc;
  if (
    doc['typ'] !== KEYFILE_TYP ||
    typeof v !== 'number' ||
    !isString(alg) ||
    !isString(pub) ||
    !isString(ciphertext) ||
    !isJsonObject(kdf) ||
    !hasExactly(kdf, ['name', 'iterations', 'salt']) ||
    !isString(kdf['name']) ||
    typeof kdf['iterations'] !== 'number' ||
    !isString(kdf['salt']) ||
    !isJsonObject(cipher) ||
    !hasExactly(cipher, ['name', 'iv']) ||
    !isString(cipher['name']) ||
    !isString(cipher['iv'])
  ) {
    throw new ProtocolError('KEYFILE_MALFORMED', 'types');
  }
  const iterations = kdf['iterations'];

  // 2. Algorithmes
  if (v !== 1 || alg !== 'ES256' || kdf['name'] !== KDF_NAME || cipher['name'] !== CIPHER_NAME) {
    throw new ProtocolError('KEYFILE_UNSUPPORTED');
  }

  // 3. Valeurs binaires
  let pubBytes: Bytes, salt: Bytes, iv: Bytes, encrypted: Bytes;
  try {
    pubBytes = decodeBase64Url(pub);
    salt = decodeBase64Url(kdf['salt']);
    iv = decodeBase64Url(cipher['iv']);
    encrypted = decodeBase64Url(ciphertext);
  } catch (error) {
    throw new ProtocolError('KEYFILE_MALFORMED', (error as Error).message);
  }
  if (pubBytes.length !== 65 || salt.length !== 16 || iv.length !== 12 || encrypted.length < 16) {
    throw new ProtocolError('KEYFILE_MALFORMED', 'longueurs');
  }

  // 4. Coût de la dérivation
  if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
    throw new ProtocolError('KEYFILE_WEAK_KDF');
  }

  // 5. Déchiffrement : mauvais mot de passe et fichier altéré donnent le même refus.
  let pkcs8: Uint8Array<ArrayBuffer>;
  try {
    pkcs8 = new Uint8Array(
      await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv, additionalData: additionalData(alg, pub) },
        await deriveKey(password, salt, iterations),
        encrypted,
      ),
    );
  } catch {
    throw new ProtocolError('KEYFILE_DECRYPT');
  }

  // 6. La clé déchiffrée est bien celle qu'annonce le fichier : elle signe un défi que la clé
  //    publique du fichier doit vérifier.
  try {
    const privateKey = await crypto.subtle.importKey('pkcs8', pkcs8, ES256_KEY, false, ['sign']);
    const publicKey = await importEs256PublicKey(pub);
    const challenge = randomBytes(32);
    const signature = await crypto.subtle.sign(ES256_SIGNATURE, privateKey, challenge);
    if (!(await crypto.subtle.verify(ES256_SIGNATURE, publicKey, signature, challenge))) {
      throw new Error('la clé privée ne correspond pas à la clé publique');
    }
    return new WebCryptoSigner(privateKey, { alg, pub });
  } catch (error) {
    throw new ProtocolError('KEYFILE_KEY_MISMATCH', (error as Error).message);
  } finally {
    pkcs8.fill(0);
  }
}
