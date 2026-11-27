import { Account, ConfigContent, Group, Network, Person, Workflow, kidOf, shorten } from 'shared';

/**
 * Document de travail d'un brouillon : la partie d'une version de configuration que les
 * administrateurs modifient. Le numéro d'ordre, la version précédente, l'auteur et la date n'y
 * sont pas : ils sont fixés au moment de figer le brouillon.
 */
export interface Working {
  adminQuorum: number;
  admins: Person[];
  users: Person[];
  groups: Group[];
  networks: Network[];
  accounts: Account[];
  workflows: Workflow[];
  maxIntentLifetime: number;
}

/** Le document de travail qui reprend une version existante. */
export function workingCopy(config: ConfigContent): Working {
  return structuredClone({
    adminQuorum: config.adminQuorum,
    admins: config.admins,
    users: config.users,
    groups: config.groups,
    networks: config.networks,
    accounts: config.accounts,
    workflows: config.workflows,
    maxIntentLifetime: config.maxIntentLifetime,
  });
}

/** Écrit un workflow sur une ligne : « A×1 → B×1 → C×2 → envoi ». */
export function describeWorkflow(workflow: Workflow): string {
  const steps = workflow.steps.map((step) => `${step.group}×${step.quorum}`).join(' → ');
  return `${workflow.initiatorGroup}×1 → ${steps} → ${workflow.senderGroup}`;
}

/** Insère une étape de validation par `group` à l'emplacement `at` (0 : avant la première). */
export function insertStep(workflow: Workflow, at: number, group: string): void {
  workflow.steps.splice(Math.max(0, Math.min(at, workflow.steps.length)), 0, { group, quorum: 1 });
}

/**
 * Déplace l'étape `from` vers un emplacement : les emplacements sont les intervalles entre les
 * étapes, de 0 (avant la première) à `steps.length` (après la dernière). Déposer une étape juste
 * avant ou juste après elle-même ne change rien.
 */
export function moveStepToSlot(workflow: Workflow, from: number, slot: number): void {
  if (from < 0 || from >= workflow.steps.length || slot < 0 || slot > workflow.steps.length) {
    return;
  }
  const [step] = workflow.steps.splice(from, 1);
  workflow.steps.splice(slot > from ? slot - 1 : slot, 0, step);
}

/**
 * Nombre de signatures qu'une transaction demande sous ce workflow : l'intention, chaque
 * validation, l'ordre d'envoi. Le protocole les veut toutes de personnes différentes.
 */
export function signaturesNeeded(workflow: Workflow): number {
  return 2 + workflow.steps.reduce((total, step) => total + Number(step.quorum), 0);
}

/** Ajouts, retraits et modifications entre deux listes d'éléments portant un identifiant. */
function compare<T extends { id: string }>(
  before: T[],
  after: T[],
): { added: T[]; removed: T[]; changed: [T, T][] } {
  const old = new Map(before.map((item) => [item.id, item]));
  const now = new Set(after.map((item) => item.id));
  return {
    added: after.filter((item) => !old.has(item.id)),
    removed: before.filter((item) => !now.has(item.id)),
    changed: after
      .filter(
        (item) => old.has(item.id) && JSON.stringify(old.get(item.id)) !== JSON.stringify(item),
      )
      .map((item) => [old.get(item.id)!, item]),
  };
}

async function keyIds(person: Person): Promise<string> {
  const ids = await Promise.all(person.keys.map((key) => kidOf(key.pub)));
  return ids.map((id) => shorten(id, 16, 8)).join(', ');
}

async function describePersons(role: string, before: Person[], after: Person[]): Promise<string[]> {
  const { added, removed, changed } = compare(before, after);
  const lines: string[] = [];
  for (const person of added) {
    lines.push(`${role} ajouté : ${person.id} (${person.name}), clé ${await keyIds(person)}`);
  }
  for (const person of removed) {
    lines.push(`${role} retiré : ${person.id}`);
  }
  for (const [old, person] of changed) {
    if (JSON.stringify(old.keys) !== JSON.stringify(person.keys)) {
      lines.push(`${role} ${person.id} : clé remplacée par ${await keyIds(person)}`);
    }
    if (old.name !== person.name) {
      lines.push(`${role} ${person.id} : renommé « ${person.name} »`);
    }
  }
  return lines;
}

/**
 * Ce qu'une version change par rapport à celle qu'elle suit, en phrases courtes.
 *
 * C'est ce que relit un administrateur avant d'approuver : une clé remplacée ou un quorum abaissé
 * ne doivent pas se perdre dans la description de la version entière. Les identifiants de clé
 * sont calculés ici, à partir des clés de la version.
 */
export async function describeChanges(
  before: ConfigContent,
  after: ConfigContent,
): Promise<string[]> {
  const lines: string[] = [];
  if (before.adminQuorum !== after.adminQuorum) {
    lines.push(`Quorum des administrateurs : ${before.adminQuorum} → ${after.adminQuorum}`);
  }
  lines.push(...(await describePersons('Administrateur', before.admins, after.admins)));
  lines.push(...(await describePersons('Utilisateur', before.users, after.users)));

  const groups = compare(before.groups, after.groups);
  for (const group of groups.added) {
    lines.push(
      `Groupe ajouté : ${group.id} (${group.name}) : ${group.members.join(', ') || 'vide'}`,
    );
  }
  for (const group of groups.removed) {
    lines.push(`Groupe retiré : ${group.id}`);
  }
  for (const [old, group] of groups.changed) {
    const members = `${old.members.join(', ') || 'vide'} → ${group.members.join(', ') || 'vide'}`;
    lines.push(
      JSON.stringify(old.members) !== JSON.stringify(group.members)
        ? `Groupe ${group.id} : membres ${members}`
        : `Groupe ${group.id} : renommé « ${group.name} »`,
    );
  }

  const networks = compare(before.networks, after.networks);
  for (const network of networks.added) {
    lines.push(`Réseau ajouté : ${network.id} (chaîne ${network.chainId})`);
  }
  for (const network of networks.removed) {
    lines.push(`Réseau retiré : ${network.id}`);
  }
  for (const [, network] of networks.changed) {
    lines.push(
      `Réseau ${network.id} modifié : chaîne ${network.chainId}, plafonds ${network.maxFeePerGasWei} et ${network.maxPriorityFeePerGasWei} wei`,
    );
  }

  const accounts = compare(before.accounts, after.accounts);
  for (const account of accounts.added) {
    lines.push(`Compte ajouté : ${account.id} — ${account.address} (${account.network})`);
  }
  for (const account of accounts.removed) {
    lines.push(`Compte retiré : ${account.id}`);
  }
  for (const [old, account] of accounts.changed) {
    const same = JSON.stringify({ ...old, active: account.active }) === JSON.stringify(account);
    lines.push(
      same
        ? `Compte ${account.id} : ${account.active ? 'réactivé' : 'désactivé'}`
        : `Compte ${account.id} modifié : ${account.address} (${account.network}), clé ${account.keyRef}`,
    );
  }

  const workflows = compare(before.workflows, after.workflows);
  for (const workflow of workflows.added) {
    lines.push(
      `Workflow ajouté : ${workflow.id}, compte ${workflow.account} : ${describeWorkflow(workflow)}`,
    );
  }
  for (const workflow of workflows.removed) {
    lines.push(`Workflow retiré : ${workflow.id}`);
  }
  for (const [old, workflow] of workflows.changed) {
    lines.push(
      `Workflow ${workflow.id}, compte ${workflow.account} : ${describeWorkflow(old)} devient ${describeWorkflow(workflow)}`,
    );
  }

  if (before.maxIntentLifetime !== after.maxIntentLifetime) {
    lines.push(
      `Durée de validité maximale d'une intention : ${before.maxIntentLifetime} s → ${after.maxIntentLifetime} s`,
    );
  }
  return lines;
}

/**
 * Les workflows qu'une version ajoute, retire ou modifie par rapport à celle qu'elle suit, dans
 * l'ordre de la nouvelle version, puis les retirés.
 */
export function changedWorkflows(
  before: ConfigContent,
  after: ConfigContent,
): { id: string; before: Workflow | null; after: Workflow | null }[] {
  const { added, removed, changed } = compare(before.workflows, after.workflows);
  const modified = new Map(changed.map(([old, now]) => [now.id, old]));
  return [
    ...after.workflows
      .filter((workflow) => added.includes(workflow) || modified.has(workflow.id))
      .map((workflow) => ({
        id: workflow.id,
        before: modified.get(workflow.id) ?? null,
        after: workflow,
      })),
    ...removed.map((workflow) => ({ id: workflow.id, before: workflow, after: null })),
  ];
}
