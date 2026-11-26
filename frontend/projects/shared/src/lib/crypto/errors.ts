/**
 * Codes de refus du protocole (docs/PROTOCOL.md, section « Codes de refus »).
 *
 * Les implémentations Java et Python rendent les mêmes noms pour les mêmes vecteurs de test.
 */
export type ProtocolErrorCode =
  | 'ENV_TOO_LARGE'
  | 'ENV_MALFORMED'
  | 'ENV_BASE64'
  | 'ENV_PAYLOAD_JSON'
  | 'ENV_PAYLOAD_FIELDS'
  | 'ENV_HEADER'
  | 'ENV_ALG'
  | 'ENV_TYPE_MISMATCH'
  | 'ENV_SIG_DUPLICATE'
  | 'ENV_TYPE_UNEXPECTED'
  | 'ENV_KEY_INVALID'
  | 'ENV_KEY_UNKNOWN'
  | 'ENV_ALG_MISMATCH'
  | 'ENV_KEY_MISSING'
  | 'ENV_SIG_INVALID'
  | 'KEYFILE_MALFORMED'
  | 'KEYFILE_UNSUPPORTED'
  | 'KEYFILE_WEAK_KDF'
  | 'KEYFILE_DECRYPT'
  | 'KEYFILE_KEY_MISMATCH';

/** Refus d'un objet du protocole, avec son code. */
export class ProtocolError extends Error {
  constructor(
    readonly code: ProtocolErrorCode,
    detail?: string,
  ) {
    super(detail ? `${code}: ${detail}` : code);
    this.name = 'ProtocolError';
  }
}
