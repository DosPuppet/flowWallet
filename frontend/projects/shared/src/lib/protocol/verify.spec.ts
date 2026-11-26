/**
 * Vérification, côté navigateur, d'un objet rendu par le serveur : la signature doit être celle
 * d'une clé que la configuration inscrit pour le signataire.
 */
import { encodeBase64Url } from '../crypto/base64url';
import { signEnvelope } from '../crypto/envelope';
import { createKeyFile, openKeyFile } from '../crypto/key-file';
import { KeyEntry, kidOf } from '../crypto/keys';
import {
  ConfigContent,
  EnrolmentContent,
  ValidationContent,
  encodeContent,
  newObjectId,
} from './objects';
import { checkSigned, keysOf, readEnrolment } from './verify';

/** Mot de passe de test, public. */
const PASSWORD = 'mot de passe de test';

function configWith(users: { id: string; key: KeyEntry }[]): ConfigContent {
  return {
    typ: 'custody.config',
    v: 1,
    id: 'cfg',
    signer: 'alice',
    iat: 1,
    seq: 1,
    prev: 'aa',
    adminQuorum: 1,
    admins: [],
    users: users.map((user) => ({ id: user.id, name: user.id, keys: [user.key] })),
    groups: [],
    networks: [],
    accounts: [],
    workflows: [],
    maxIntentLifetime: 3600,
  };
}

describe('Vérification des objets signés reçus du serveur', () => {
  const content: ValidationContent = {
    typ: 'custody.validation',
    v: 1,
    id: newObjectId(),
    signer: 'chloe',
    iat: 1_800_000_000,
    intent: 'ab'.repeat(32),
    step: 1,
    decision: 'approve',
    prev: [],
  };
  let chloe: KeyEntry;
  let other: KeyEntry;
  let envelope: string;

  beforeAll(async () => {
    const created = await createKeyFile(PASSWORD);
    chloe = created.key;
    other = (await createKeyFile(PASSWORD)).key;
    const signer = await openKeyFile(created.file, PASSWORD);
    envelope = encodeBase64Url(await signEnvelope(encodeContent(content), [signer]));
  });

  it('tient pour vérifié un objet signé par la clé inscrite pour son signataire', async () => {
    const checked = await checkSigned<ValidationContent>(
      envelope,
      configWith([{ id: 'chloe', key: chloe }]),
      'custody.validation',
    );

    expect(checked.verified).toBe(true);
    expect(checked.error).toBeNull();
    expect(checked.content).toEqual(content);
    expect(checked.text).toBe(new TextDecoder().decode(encodeContent(content)));
    expect(checked.hash).toMatch(/^[0-9a-f]{64}$/);
  });

  it('rend l’objet, mais non vérifié, si la configuration inscrit une autre clé', async () => {
    const checked = await checkSigned<ValidationContent>(
      envelope,
      configWith([{ id: 'chloe', key: other }]),
      'custody.validation',
    );

    expect(checked.verified).toBe(false);
    expect(checked.error).toBe('ENV_KEY_UNKNOWN');
    expect(checked.content.signer).toBe('chloe');
  });

  it('ne vérifie pas un objet dont le signataire est inconnu de la configuration', async () => {
    const config = configWith([{ id: 'david', key: chloe }]);

    expect(keysOf(config, 'chloe')).toEqual([]);
    expect((await checkSigned(envelope, config, 'custody.validation')).verified).toBe(false);
  });

  it('ne vérifie pas un objet d’un autre type que celui attendu', async () => {
    const checked = await checkSigned(
      envelope,
      configWith([{ id: 'chloe', key: chloe }]),
      'custody.send-order',
    );

    expect(checked.verified).toBe(false);
    expect(checked.error).toBe('ENV_TYPE_UNEXPECTED');
  });
});

describe('Relecture des demandes d’enrôlement', () => {
  async function enrolment(
    announced: (own: KeyEntry, other: KeyEntry) => KeyEntry[],
  ): Promise<string> {
    const created = await createKeyFile(PASSWORD);
    const other = (await createKeyFile(PASSWORD)).key;
    const content: EnrolmentContent = {
      typ: 'custody.enrolment',
      v: 1,
      id: newObjectId(),
      signer: 'gaston',
      iat: 1_800_000_000,
      invitation: 'code',
      keys: announced(created.key, other),
    };
    const signer = await openKeyFile(created.file, PASSWORD);
    return encodeBase64Url(await signEnvelope(encodeContent(content), [signer]));
  }

  it('rend la personne, ses clés, et des identifiants de clé calculés ici', async () => {
    let key: KeyEntry | null = null;
    const envelope = await enrolment((own) => [(key = own)]);

    const checked = await readEnrolment(envelope);

    expect(checked.personId).toBe('gaston');
    expect(checked.keys).toEqual([key]);
    expect(checked.keyIds).toEqual([await kidOf(key!.pub)]);
  });

  it('refuse une demande qui présente une clé que son auteur ne détient pas', async () => {
    const envelope = await enrolment((_own, other) => [other]);

    await expect(readEnrolment(envelope)).rejects.toMatchObject({ code: 'ENV_KEY_UNKNOWN' });
  });
});
