import { Bytes } from './bytes';

const ALPHABET = /^[A-Za-z0-9_-]*$/;

/** Encode en base64url (RFC 4648 §5), sans caractère de remplissage « = ». */
export function encodeBase64Url(data: Uint8Array): string {
  let binary = '';
  for (const byte of data) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/**
 * Décode un texte base64url ; lève `RangeError` s'il n'est pas dans sa forme canonique.
 *
 * Sont refusés : un caractère hors alphabet, le remplissage « = », une longueur impossible et
 * des bits de fin non nuls. Deux textes différents ne donnent ainsi jamais les mêmes octets.
 */
export function decodeBase64Url(text: string): Bytes {
  if (!ALPHABET.test(text) || text.length % 4 === 1) {
    throw new RangeError('base64url invalide');
  }
  const binary = atob(text.replace(/-/g, '+').replace(/_/g, '/'));
  const data = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    data[i] = binary.charCodeAt(i);
  }
  if (encodeBase64Url(data) !== text) {
    throw new RangeError('base64url non canonique');
  }
  return data;
}
