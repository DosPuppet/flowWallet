/** Ce dont les applications ont besoin dans le navigateur pour garder et utiliser une clé. */
export interface BrowserSupport {
  /** Origine sécurisée (HTTPS, ou `http://localhost`) : sans elle, WebCrypto est absent. */
  secureContext: boolean;
  /** `crypto.subtle` : génération de clé, signature, chiffrement. */
  webCrypto: boolean;
  /** IndexedDB : rangement de la clé chiffrée. */
  indexedDb: boolean;
}

/** Contrôle le navigateur courant. */
export function checkBrowserSupport(): BrowserSupport {
  return {
    secureContext: globalThis.isSecureContext === true,
    webCrypto: typeof globalThis.crypto?.subtle !== 'undefined',
    indexedDb: typeof globalThis.indexedDB !== 'undefined',
  };
}

/** Vrai si tout ce qu'il faut est présent. */
export function isBrowserSupported(support: BrowserSupport): boolean {
  return support.secureContext && support.webCrypto && support.indexedDb;
}
