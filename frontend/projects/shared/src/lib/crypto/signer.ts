import { encodeBase64Url } from './base64url';
import { utf8 } from './bytes';
import { ES256_SIGNATURE, KeyEntry, kidOf } from './keys';

/** Une entrée de la liste `signatures` d'une enveloppe. */
export interface SignatureEntryJson {
  /** En-tête protégé, en base64url. */
  protected: string;
  /** Signature, en base64url. */
  signature: string;
}

/**
 * Ce qui signe pour une personne.
 *
 * Un `Signer` rend une entrée de signature complète, en-tête protégé compris : c'est ce qui
 * permettra de brancher une YubiKey (WebAuthn), dont la signature porte sur d'autres octets et
 * s'accompagne de données propres.
 */
export interface Signer {
  /** Clé publique correspondante, telle qu'elle est inscrite dans la configuration. */
  readonly key: KeyEntry;

  /**
   * Signe un contenu déjà encodé.
   *
   * @param payloadB64 contenu en base64url, tel qu'il figurera dans l'enveloppe
   * @param typ type de l'objet, répété dans l'en-tête protégé
   */
  sign(payloadB64: string, typ: string): Promise<SignatureEntryJson>;
}

/** Signature ES256 par une clé privée WebCrypto (non extractible dans l'usage normal). */
export class WebCryptoSigner implements Signer {
  constructor(
    private readonly privateKey: CryptoKey,
    readonly key: KeyEntry,
  ) {}

  async sign(payloadB64: string, typ: string): Promise<SignatureEntryJson> {
    const header = JSON.stringify({ alg: 'ES256', kid: await kidOf(this.key.pub), typ });
    const protectedB64 = encodeBase64Url(utf8(header));
    // Entrée de signature JWS : ASCII(en-tête protégé) || '.' || ASCII(contenu).
    const signature = await crypto.subtle.sign(
      ES256_SIGNATURE,
      this.privateKey,
      utf8(`${protectedB64}.${payloadB64}`),
    );
    return { protected: protectedB64, signature: encodeBase64Url(new Uint8Array(signature)) };
  }
}
