/**
 * Octets adossés à un `ArrayBuffer` : c'est la forme qu'attend WebCrypto.
 */
export type Bytes = Uint8Array<ArrayBuffer>;

/** Octets UTF-8 d'un texte. */
export function utf8(text: string): Bytes {
  return new TextEncoder().encode(text);
}

/** Octets aléatoires tirés du générateur du navigateur. */
export function randomBytes(length: number): Bytes {
  return crypto.getRandomValues(new Uint8Array(length));
}

/** SHA-256 des octets, en hexadécimal minuscule (64 caractères). */
export async function sha256Hex(data: Bytes): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', data));
  return Array.from(digest, (byte) => byte.toString(16).padStart(2, '0')).join('');
}
