/** Document de travail d'un brouillon. */
import { ConfigContent, Workflow, kidOf, shorten } from 'shared';
import { describeChanges, describeWorkflow, workingCopy } from './draft-model';

const workflow: Workflow = {
  id: 'wf-main',
  name: 'Transfert',
  account: 'acc-main',
  intentKind: 'eth.transfer',
  initiatorGroup: 'grp-a',
  steps: [
    { group: 'grp-b', quorum: 1 },
    { group: 'grp-c', quorum: 2 },
  ],
  senderGroup: 'grp-send',
};

describe('Document de travail', () => {
  it('écrit un workflow sur une ligne, de l’initiateur à l’envoi', () => {
    expect(describeWorkflow(workflow)).toBe('grp-a×1 → grp-b×1 → grp-c×2 → grp-send');
  });

  it('reprend une version sans ce qui est fixé au moment de figer, et sans la partager', () => {
    const config: ConfigContent = {
      typ: 'custody.config',
      v: 1,
      id: 'cfg-1',
      signer: 'alice',
      iat: 1_800_000_000,
      seq: 3,
      prev: 'ab'.repeat(32),
      adminQuorum: 2,
      admins: [{ id: 'alice', name: 'Alice', keys: [{ alg: 'ES256', pub: 'cHVi' }] }],
      users: [],
      groups: [{ id: 'grp-a', name: 'Initiateurs', members: [] }],
      networks: [],
      accounts: [],
      workflows: [workflow],
      maxIntentLifetime: 86400,
    };

    const working = workingCopy(config);

    expect(Object.keys(working).sort()).toEqual(
      [
        'accounts',
        'adminQuorum',
        'admins',
        'groups',
        'maxIntentLifetime',
        'networks',
        'users',
        'workflows',
      ].sort(),
    );
    working.workflows[0].steps.pop();
    working.groups[0].members.push('bruno');
    expect(config.workflows[0].steps).toHaveLength(2);
    expect(config.groups[0].members).toEqual([]);
  });
});

describe('Ce qu’une version change', () => {
  const alice = { id: 'alice', name: 'Alice', keys: [{ alg: 'ES256' as const, pub: 'YWxpY2U' }] };
  const bruno = { id: 'bruno', name: 'Bruno', keys: [{ alg: 'ES256' as const, pub: 'YnJ1bm8' }] };
  const base: ConfigContent = {
    typ: 'custody.config',
    v: 1,
    id: 'cfg-1',
    signer: 'alice',
    iat: 1_800_000_000,
    seq: 1,
    prev: 'ab'.repeat(32),
    adminQuorum: 2,
    admins: [alice],
    users: [bruno],
    groups: [
      { id: 'grp-a', name: 'Initiateurs', members: ['bruno'] },
      { id: 'grp-c', name: 'Direction', members: [] },
    ],
    networks: [],
    accounts: [
      {
        id: 'acc-main',
        name: 'Compte',
        network: 'local',
        address: '0x' + '11'.repeat(20),
        keyRef: 'key-1',
        active: true,
      },
    ],
    workflows: [workflow],
    maxIntentLifetime: 86400,
  };

  it('ne dit rien de deux versions qui ne diffèrent que par leur en-tête', async () => {
    expect(
      await describeChanges(base, { ...base, id: 'cfg-2', seq: 2, iat: 1_800_000_600 }),
    ).toEqual([]);
  });

  it('signale une clé remplacée, avec l’identifiant de la nouvelle clé', async () => {
    const replaced = { ...bruno, keys: [{ alg: 'ES256' as const, pub: 'YXV0cmU' }] };

    const changes = await describeChanges(base, { ...base, users: [replaced] });

    expect(changes).toEqual([
      `Utilisateur bruno : clé remplacée par ${shorten(await kidOf('YXV0cmU'), 16, 8)}`,
    ]);
  });

  it('signale un quorum abaissé, une étape modifiée, un compte désactivé, une personne ajoutée ou retirée', async () => {
    const chloe = { id: 'chloe', name: 'Chloé', keys: [{ alg: 'ES256' as const, pub: 'Y2hsb2U' }] };
    const next: ConfigContent = {
      ...base,
      adminQuorum: 1,
      users: [chloe],
      groups: [
        { id: 'grp-a', name: 'Initiateurs', members: ['chloe'] },
        { id: 'grp-send', name: 'Envoi', members: [] },
      ],
      accounts: [{ ...base.accounts[0], active: false }],
      workflows: [{ ...workflow, steps: [{ group: 'grp-b', quorum: 1 }] }],
      maxIntentLifetime: 3600,
    };

    expect(await describeChanges(base, next)).toEqual([
      'Quorum des administrateurs : 2 → 1',
      `Utilisateur ajouté : chloe (Chloé), clé ${shorten(await kidOf('Y2hsb2U'), 16, 8)}`,
      'Utilisateur retiré : bruno',
      'Groupe ajouté : grp-send (Envoi) : vide',
      'Groupe retiré : grp-c',
      'Groupe grp-a : membres bruno → chloe',
      'Compte acc-main : désactivé',
      'Workflow wf-main, compte acc-main : grp-a×1 → grp-b×1 → grp-c×2 → grp-send devient grp-a×1 → grp-b×1 → grp-send',
      "Durée de validité maximale d'une intention : 86400 s → 3600 s",
    ]);
  });
});
