import { decodeBase64Url } from './base64url';
import { sha256Hex } from './bytes';

/** Clé publique inscrite dans la configuration pour une personne. */
export interface KeyEntry {
  /** Algorithme de signature ; aujourd'hui `ES256` seulement. */
  alg: string;
  /** Clé publique en base64url ; pour ES256, le point non compressé de 65 octets. */
  pub: string;
}

/** Paramètres WebCrypto de ES256 : ECDSA sur la courbe P-256. */
export const ES256_KEY = { name: 'ECDSA', namedCurve: 'P-256' } as const;

/** Paramètres WebCrypto d'une signature ES256 ; WebCrypto rend le format brut `r || s`. */
export const ES256_SIGNATURE = { name: 'ECDSA', hash: 'SHA-256' } as const;

/** Identifiant d'une clé : SHA-256 des octets de la clé publique, en hexadécimal. */
export async function kidOf(pub: string): Promise<string> {
  return sha256Hex(decodeBase64Url(pub));
}

/**
 * Importe une clé publique ES256 pour la vérification.
 *
 * Lève une erreur si les octets ne sont pas un point non compressé de la courbe P-256.
 */
export async function importEs256PublicKey(pub: string): Promise<CryptoKey> {
  const raw = decodeBase64Url(pub);
  if (raw.length !== 65 || raw[0] !== 0x04) {
    throw new RangeError('point non compressé de 65 octets attendu');
  }
  return crypto.subtle.importKey('raw', raw, ES256_KEY, false, ['verify']);
}
