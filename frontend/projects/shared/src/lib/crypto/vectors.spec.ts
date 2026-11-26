/**
 * Preuve du lot 0, côté TypeScript : les vecteurs communs de `protocol/vectors/` donnent le même
 * résultat qu'en Java et en Python.
 *
 * Ces tests tournent sous Node (Vitest) avec le WebCrypto de Node ; les mêmes fonctions sont
 * exercées dans Chromium par `tools/tests/` (page de preuve).
 */
import envelopeVectors from '../../../../../../protocol/vectors/envelopes.json';
import keyfileVectors from '../../../../../../protocol/vectors/keyfiles.json';
import strictJsonVectors from '../../../../../../protocol/vectors/strict-json.json';
import { decodeBase64Url, encodeBase64Url } from './base64url';
import { utf8 } from './bytes';
import { openEnvelope, parseEnvelope, signEnvelope } from './envelope';
import { ProtocolError } from './errors';
import { createKeyFile, openKeyFile } from './key-file';
import { KeyEntry } from './keys';
import { parseStrictJson, StrictJsonError } from './strict-json';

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

describe('JSON strict — vecteurs communs', () => {
  for (const testCase of strictJsonVectors.cases as {
    name: string;
    input: string;
    accept: boolean;
    expect?: unknown;
  }[]) {
    it(testCase.name, () => {
      const input = decodeBase64Url(testCase.input);
      if (testCase.accept) {
        const parsed = parseStrictJson(input);
        if ('expect' in testCase) {
          expect(parsed).toEqual(testCase.expect);
        }
      } else {
        expect(() => parseStrictJson(input)).toThrow(StrictJsonError);
      }
    });
  }
});

describe('Enveloppe signée — vecteurs communs', () => {
  const cases = envelopeVectors.cases as {
    name: string;
    producer: string;
    envelope: string;
    keys: KeyEntry[];
    expectedTyp: string | null;
    expect: string;
    contentHash?: string;
  }[];

  for (const testCase of cases) {
    it(`${testCase.producer} / ${testCase.name}`, async () => {
      const data = decodeBase64Url(testCase.envelope);

      const actual = await outcome(() =>
        openEnvelope(data, testCase.keys, testCase.expectedTyp ?? undefined),
      );

      expect(actual).toBe(testCase.expect);
      if (testCase.contentHash) {
        expect((await parseEnvelope(data)).contentHash).toBe(testCase.contentHash);
      }
    });
  }

  it('couvre les trois producteurs', () => {
    const producers = new Set(cases.filter((c) => c.expect === 'OK').map((c) => c.producer));

    expect([...producers].sort()).toEqual(['chromium', 'java', 'python']);
  });

  it('refuse une enveloppe trop grande avant de la lire', async () => {
    expect(await outcome(() => parseEnvelope(new Uint8Array(1_048_577)))).toBe('ENV_TOO_LARGE');
  });
});

describe('Fichier de clé — vecteurs communs', () => {
  const cases = keyfileVectors.cases as {
    name: string;
    producer: string;
    keyfile: string;
    password: string;
    expect: string;
    pub?: string;
  }[];

  for (const testCase of cases) {
    it(`${testCase.producer} / ${testCase.name}`, async () => {
      const data = decodeBase64Url(testCase.keyfile);

      const actual = await outcome(() => openKeyFile(data, testCase.password));

      expect(actual).toBe(testCase.expect);
      if (testCase.pub) {
        expect((await openKeyFile(data, testCase.password)).key.pub).toBe(testCase.pub);
      }
    });
  }
});

describe('Création de clé et signature', () => {
  const content = utf8(
    JSON.stringify({
      typ: 'custody.login',
      v: 1,
      id: encodeBase64Url(new Uint8Array(16)),
      signer: 'bruno',
      iat: 1,
    }),
  );

  it('signe avec une clé relue de son fichier, puis vérifie', async () => {
    const created = await createKeyFile('mot de passe');
    const signer = await openKeyFile(created.file, 'mot de passe');

    const envelope = await signEnvelope(content, [signer]);

    const opened = await openEnvelope(envelope, [created.key], 'custody.login');
    expect(opened.signer).toBe('bruno');
    expect(encodeBase64Url(opened.payloadBytes)).toBe(encodeBase64Url(content));
  });

  it('refuse le fichier avec un autre mot de passe', async () => {
    const created = await createKeyFile('mot de passe');

    expect(await outcome(() => openKeyFile(created.file, 'autre'))).toBe('KEYFILE_DECRYPT');
  });
});
