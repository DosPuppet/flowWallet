/** Document de travail d'un brouillon. */
import { ConfigContent, Workflow, kidOf, shorten } from 'shared';
import {
  changedWorkflows,
  describeChanges,
  describeWorkflow,
  insertStep,
  moveStepToSlot,
  signaturesNeeded,
  workingCopy,
} from './draft-model';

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

  it('compte les signatures d’une transaction : intention, validations, envoi', () => {
    expect(signaturesNeeded(workflow)).toBe(5);
    expect(signaturesNeeded({ ...workflow, steps: [] })).toBe(2);
  });

  it('insère une étape à un emplacement, avec une validation', () => {
    const edited = structuredClone(workflow);
    insertStep(edited, 0, 'grp-x');
    insertStep(edited, 3, 'grp-y');
    insertStep(edited, 99, 'grp-z');
    expect(describeWorkflow(edited)).toBe(
      'grp-a×1 → grp-x×1 → grp-b×1 → grp-c×2 → grp-y×1 → grp-z×1 → grp-send',
    );
  });

  it('déplace une étape vers un emplacement, avant ou après elle', () => {
    const three = (): typeof workflow => ({
      ...workflow,
      steps: [
        { group: 'x', quorum: 1 },
        { group: 'y', quorum: 1 },
        { group: 'z', quorum: 1 },
      ],
    });
    const order = (slot: number, from: number): string => {
      const edited = three();
      moveStepToSlot(edited, from, slot);
      return edited.steps.map((step) => step.group).join('');
    };
    expect(order(0, 2)).toBe('zxy');
    expect(order(3, 0)).toBe('yzx');
    expect(order(2, 0)).toBe('yxz');
    // Juste avant ou juste après elle-même : rien ne bouge ; hors bornes non plus.
    expect(order(1, 1)).toBe('xyz');
    expect(order(2, 1)).toBe('xyz');
    expect(order(4, 1)).toBe('xyz');
    expect(order(0, 5)).toBe('xyz');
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

  it('donne, pour les schémas, chaque workflow ajouté, modifié ou retiré, avant et après', () => {
    const shorter = { ...workflow, steps: [{ group: 'grp-b', quorum: 1 }] };
    const added = { ...workflow, id: 'wf-new', account: 'acc-2' };
    const kept = { ...workflow, id: 'wf-kept', account: 'acc-3' };
    const before = { ...base, workflows: [workflow, kept, { ...workflow, id: 'wf-old' }] };
    const after = { ...base, workflows: [added, shorter, kept] };

    expect(changedWorkflows(before, after)).toEqual([
      { id: 'wf-new', before: null, after: added },
      { id: 'wf-main', before: workflow, after: shorter },
      { id: 'wf-old', before: { ...workflow, id: 'wf-old' }, after: null },
    ]);
    expect(changedWorkflows(base, base)).toEqual([]);
  });
});
