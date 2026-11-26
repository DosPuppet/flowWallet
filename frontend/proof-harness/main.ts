/**
 * Page de preuve du lot 0 : expose la cryptographie de la bibliothèque partagée à un pilote
 * externe (Playwright, depuis `tools/proof/chromium.py`), pour l'exercer dans un vrai Chromium.
 *
 * Cette page ne fait partie ni du wallet ni du concepteur : elle n'est jamais servie avec eux.
 * Elle n'ajoute aucun chemin de signature ; elle appelle les mêmes fonctions que les applications.
 */
import {
  createKeyFile,
  decodeBase64Url,
  encodeBase64Url,
  ES256_KEY,
  JsonValue,
  KeyEntry,
  openEnvelope,
  openKeyFile,
  parseStrictJson,
  ProtocolError,
  signEnvelope,
  StrictJsonError,
  WebCryptoSigner,
} from '../projects/shared/src/lib/crypto';

/** `OK` ou le code de refus. */
async function outcome(action: () => Promise<unknown>): Promise<string> {
  try {
    await action();
    return 'OK';
  } catch (error) {
    if (error instanceof ProtocolError) {
      return error.code;
    }
    throw error;
  }
}

const custodyProof = {
  /** Vérifie une enveloppe ; rend `OK` ou le code de refus. */
  verify(args: {
    envelope: string;
    keys: KeyEntry[];
    expectedTyp?: string | null;
  }): Promise<string> {
    return outcome(() =>
      openEnvelope(decodeBase64Url(args.envelope), args.keys, args.expectedTyp ?? undefined),
    );
  },

  /** Crée une clé non extractible dans le navigateur et signe le contenu donné. */
  async generateAndSign(args: { payload: string }): Promise<{ envelope: string; key: KeyEntry }> {
    const pair = await crypto.subtle.generateKey(ES256_KEY, false, ['sign', 'verify']);
    const pub = encodeBase64Url(
      new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey)),
    );
    const key: KeyEntry = { alg: 'ES256', pub };
    const envelope = await signEnvelope(decodeBase64Url(args.payload), [
      new WebCryptoSigner(pair.privateKey, key),
    ]);
    return { envelope: encodeBase64Url(envelope), key };
  },

  /** Crée une clé et son fichier chiffré, comme à l'enrôlement. */
  async createKeyFile(args: { password: string }): Promise<{ keyfile: string; key: KeyEntry }> {
    const created = await createKeyFile(args.password);
    return { keyfile: encodeBase64Url(created.file), key: created.key };
  },

  /** Ouvre un fichier de clé ; rend `OK` et la clé publique, ou le code de refus. */
  async openKeyFile(args: {
    keyfile: string;
    password: string;
  }): Promise<{ result: string; pub?: string }> {
    let pub: string | undefined;
    const result = await outcome(async () => {
      pub = (await openKeyFile(decodeBase64Url(args.keyfile), args.password)).key.pub;
    });
    return { result, pub };
  },

  /** Ouvre un fichier de clé avec son mot de passe et signe le contenu donné. */
  async signWithKeyFile(args: {
    keyfile: string;
    password: string;
    payload: string;
  }): Promise<{ envelope: string }> {
    const signer = await openKeyFile(decodeBase64Url(args.keyfile), args.password);
    return {
      envelope: encodeBase64Url(await signEnvelope(decodeBase64Url(args.payload), [signer])),
    };
  },

  /** Lit du JSON strict ; rend la valeur lue, ou `accept: false`. */
  strictJson(args: { input: string }): { accept: boolean; value?: JsonValue } {
    try {
      return { accept: true, value: parseStrictJson(decodeBase64Url(args.input)) };
    } catch (error) {
      if (error instanceof StrictJsonError) {
        return { accept: false };
      }
      throw error;
    }
  },

  /** Ce que le navigateur offre : contexte sécurisé, WebCrypto, IndexedDB. */
  environment(): {
    secureContext: boolean;
    subtle: boolean;
    indexedDb: boolean;
    userAgent: string;
  } {
    return {
      secureContext: window.isSecureContext,
      subtle: typeof crypto.subtle !== 'undefined',
      indexedDb: typeof indexedDB !== 'undefined',
      userAgent: navigator.userAgent,
    };
  },
};

(window as unknown as { custodyProof: typeof custodyProof }).custodyProof = custodyProof;
