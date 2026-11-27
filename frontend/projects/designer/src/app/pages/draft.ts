import { Component, OnDestroy, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import {
  ApiClient,
  CheckedObject,
  ConfigApprovalContent,
  ConfigContent,
  ConfigService,
  DraftView,
  EnrolmentView,
  GatewayReader,
  Group,
  IdentityService,
  SignPanel,
  SignedContent,
  SignedResult,
  Workflow,
  checkSigned,
  decodeBase64Url,
  describeError,
  kidOf,
  newObjectId,
  nowSeconds,
  parseEnvelope,
  shorten,
} from 'shared';
import { Working, changedWorkflows, describeChanges, describeWorkflow } from './draft-model';
import { DRAFT_STATUS } from './home';
import { WorkflowBuilder } from '../workflow/workflow-builder';

/** Ce que l'administrateur s'apprête à signer sur ce brouillon. */
/** Un workflow que la version figée ajoute, retire ou modifie : son schéma avant et après. */
interface WorkflowChange {
  id: string;
  before: Workflow | null;
  after: Workflow | null;
}

interface Pending {
  kind: 'freeze' | 'approval';
  content: SignedContent;
  summary: [string, string][];
  label: string;
}

/**
 * Un brouillon de configuration, de la rédaction à la publication.
 *
 * Tant qu'il est en cours de rédaction, c'est un document de travail : personnes, groupes,
 * réseaux, comptes, workflows et leurs étapes. Pour le figer, son auteur signe la version
 * complète ; à partir de là elle ne change plus, et c'est son empreinte que les administrateurs
 * approuvent. Au quorum, le serveur la présente à la passerelle.
 */
@Component({
  selector: 'designer-draft',
  imports: [FormsModule, SignPanel, WorkflowBuilder],
  templateUrl: './draft.html',
})
export class DraftPage implements OnDestroy {
  private readonly api = inject(ApiClient);
  private readonly config = inject(ConfigService);
  private readonly gateway = inject(GatewayReader);
  private readonly identity = inject(IdentityService);
  private readonly id = Number(inject(ActivatedRoute).snapshot.paramMap.get('id'));

  protected readonly draft = signal<DraftView | null>(null);
  protected readonly working = signal<Working | null>(null);
  protected readonly frozen = signal<CheckedObject<ConfigContent> | null>(null);
  /** Ce que la version figée change par rapport à celle qu'elle suit. */
  protected readonly changes = signal<string[]>([]);
  /** La version que suit la version figée, lue auprès de la passerelle. */
  protected readonly previous = signal<ConfigContent | null>(null);
  /** Les workflows que la version figée change, pour les montrer en schéma, avant et après. */
  protected readonly workflowChanges = signal<WorkflowChange[]>([]);
  protected readonly enrolments = signal<EnrolmentView[]>([]);
  protected readonly pending = signal<Pending | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly saved = signal(false);
  /** Augmente à chaque modification du document de travail : les schémas se redessinent. */
  protected readonly revision = signal(0);
  /** Identifiant de chaque clé inscrite, par clé publique : c'est lui que les personnes comparent. */
  protected readonly kids = signal<Record<string, string>>({});

  protected readonly status = DRAFT_STATUS;
  protected readonly short = shorten;

  // Saisies des formulaires d'ajout.
  protected names: Record<string, string> = {};
  protected groupId = '';
  protected groupName = '';
  protected accountId = '';
  protected accountName = '';
  protected accountNetwork = '';
  protected networkId = '';
  protected networkName = '';
  protected networkChainId: number | null = null;
  protected networkMaxFee = '100000000000';
  protected networkMaxTip = '2000000000';
  protected workflowId = '';
  protected workflowName = '';
  protected workflowAccount = '';
  protected workflowInitiator = '';
  protected workflowSender = '';

  private readonly timer = setInterval(() => void this.poll(), 2000);

  /** Demandes d'enrôlement dont la personne n'est pas encore dans le brouillon (la plus récente par personne). */
  protected readonly newcomers = computed(() => {
    const working = this.working();
    if (!working) {
      return [];
    }
    const known = new Set([...working.admins, ...working.users].map((person) => person.id));
    const latest = new Map<string, EnrolmentView>();
    for (const enrolment of [...this.enrolments()].reverse()) {
      latest.set(enrolment.personId, enrolment);
    }
    return [...latest.values()].filter((enrolment) => !known.has(enrolment.personId));
  });

  protected readonly hasApproved = computed(() =>
    (this.draft()?.approvals ?? []).some(
      (approval) => approval.signer === this.identity.session()?.signer,
    ),
  );

  constructor() {
    void this.load();
  }

  ngOnDestroy(): void {
    clearInterval(this.timer);
  }

  private async load(): Promise<void> {
    try {
      const draft = await this.api.draft(this.id);
      this.draft.set(draft);
      if (draft.status === 'EDITING') {
        const working = draft.content as Working;
        this.working.set(working);
        this.accountNetwork = this.accountNetwork || (working.networks[0]?.id ?? '');
        const kids: Record<string, string> = {};
        for (const person of [...working.admins, ...working.users]) {
          for (const key of person.keys) {
            kids[key.pub] = await kidOf(key.pub);
          }
        }
        this.kids.set(kids);
        this.enrolments.set(await this.api.enrolments());
      } else if (draft.envelope) {
        // La version signée est relue ici. Sa signature est vérifiée avec les clés que la version
        // qu'elle suit inscrit pour son auteur, qui doit en être un administrateur : c'est la
        // règle qu'appliquera la passerelle.
        const read = await parseEnvelope(decodeBase64Url(draft.envelope));
        const follows = (read.payload as unknown as ConfigContent).prev;
        const previous = follows ? await this.gateway.version(follows) : null;
        if (!previous) {
          throw new Error('La version que suit ce brouillon est inconnue de la passerelle.');
        }
        const signed = await checkSigned<ConfigContent>(
          draft.envelope,
          previous.config,
          'custody.config',
        );
        const byAdmin = previous.config.admins.some((admin) => admin.id === signed.content.signer);
        this.changes.set(await describeChanges(previous.config, signed.content));
        this.previous.set(previous.config);
        this.workflowChanges.set(changedWorkflows(previous.config, signed.content));
        this.frozen.set(
          signed.verified && !byAdmin
            ? { ...signed, verified: false, error: "l'auteur n'est pas administrateur" }
            : signed,
        );
      }
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  /** Un brouillon figé change par l'action des autres administrateurs : on le relit. */
  private async poll(): Promise<void> {
    if (this.draft()?.status === 'FROZEN' && !this.pending()) {
      try {
        const draft = await this.api.draft(this.id);
        this.draft.set(draft);
        if (draft.status === 'PUBLISHED') {
          await this.config.refresh();
        }
      } catch {
        // on réessaiera
      }
    }
  }

  /** Signale à l'affichage que le document de travail a changé. */
  protected touch(): void {
    this.working.update((working) => (working ? { ...working } : working));
    this.revision.update((revision) => revision + 1);
    this.saved.set(false);
  }

  protected ids(persons: { id: string }[]): string {
    return persons.map((person) => person.id).join(', ');
  }

  protected approvers(draft: DraftView): string {
    return draft.approvals.map((approval) => approval.signer).join(', ');
  }

  // --- Personnes -------------------------------------------------------------------------------

  protected addPerson(enrolment: EnrolmentView, role: 'admins' | 'users'): void {
    const name = (this.names[enrolment.personId] ?? '').trim() || enrolment.personId;
    this.working()![role].push({ id: enrolment.personId, name, keys: enrolment.keys });
    this.kids.update((kids) => ({ ...kids, [enrolment.keys[0].pub]: enrolment.keyIds[0] }));
    this.touch();
  }

  protected removePerson(role: 'admins' | 'users', id: string): void {
    const working = this.working()!;
    working[role] = working[role].filter((person) => person.id !== id);
    for (const group of working.groups) {
      group.members = group.members.filter((member) => member !== id);
    }
    this.touch();
  }

  // --- Groupes ---------------------------------------------------------------------------------

  protected addGroup(): void {
    this.working()!.groups.push({
      id: this.groupId.trim(),
      name: this.groupName.trim() || this.groupId.trim(),
      members: [],
    });
    this.groupId = '';
    this.groupName = '';
    this.touch();
  }

  protected removeGroup(id: string): void {
    const working = this.working()!;
    working.groups = working.groups.filter((group) => group.id !== id);
    this.touch();
  }

  protected toggleMember(group: Group, userId: string, event: Event): void {
    const checked = (event.target as HTMLInputElement).checked;
    group.members = checked
      ? [...group.members, userId]
      : group.members.filter((member) => member !== userId);
    this.touch();
  }

  // --- Réseaux et comptes ----------------------------------------------------------------------

  protected hasLocalNetwork(): boolean {
    return this.working()!.networks.some((network) => network.id === 'local');
  }

  /** Le nœud Ethereum local (anvil) : c'est le réseau de la version locale. */
  protected addLocalNetwork(): void {
    this.working()!.networks.push({
      id: 'local',
      name: 'Nœud Ethereum local',
      chainId: 31337,
      maxFeePerGasWei: '100000000000',
      maxPriorityFeePerGasWei: '2000000000',
    });
    this.accountNetwork = this.accountNetwork || 'local';
    this.touch();
  }

  /** Un autre réseau, par exemple Sepolia (identifiant de chaîne 11155111). */
  protected addNetwork(): void {
    const id = this.networkId.trim();
    this.working()!.networks.push({
      id,
      name: this.networkName.trim() || id,
      chainId: Number(this.networkChainId),
      maxFeePerGasWei: this.networkMaxFee.trim(),
      maxPriorityFeePerGasWei: this.networkMaxTip.trim(),
    });
    this.accountNetwork = this.accountNetwork || id;
    this.networkId = '';
    this.networkName = '';
    this.networkChainId = null;
    this.touch();
  }

  protected removeNetwork(id: string): void {
    const working = this.working()!;
    working.networks = working.networks.filter((network) => network.id !== id);
    if (this.accountNetwork === id) {
      this.accountNetwork = working.networks[0]?.id ?? '';
    }
    this.touch();
  }

  /** Crée la clé du compte dans le HSM (par la passerelle), puis inscrit le compte avec son adresse. */
  protected async addAccount(): Promise<void> {
    this.error.set(null);
    try {
      const key = await this.api.createKey();
      this.working()!.accounts.push({
        id: this.accountId.trim(),
        name: this.accountName.trim() || this.accountId.trim(),
        network: this.accountNetwork || this.working()!.networks[0]?.id,
        address: key.address,
        keyRef: key.keyRef,
        active: true,
      });
      this.accountId = '';
      this.accountName = '';
      this.touch();
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  // --- Workflows et étapes ---------------------------------------------------------------------

  protected addWorkflow(): void {
    this.working()!.workflows.push({
      id: this.workflowId.trim(),
      name: this.workflowName.trim() || this.workflowId.trim(),
      account: this.workflowAccount,
      intentKind: 'eth.transfer',
      initiatorGroup: this.workflowInitiator,
      steps: [],
      senderGroup: this.workflowSender,
    });
    this.workflowId = '';
    this.workflowName = '';
    this.touch();
  }

  protected removeWorkflow(id: string): void {
    const working = this.working()!;
    working.workflows = working.workflows.filter((workflow) => workflow.id !== id);
    this.touch();
  }

  // --- Enregistrer, figer, approuver -----------------------------------------------------------

  protected async save(): Promise<void> {
    try {
      await this.api.updateDraft(this.id, this.working());
      this.saved.set(true);
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  /** Compose la version complète qui suit la version courante, et la donne à relire avant signature. */
  protected async freeze(): Promise<void> {
    await this.save();
    const head = await this.config.refresh();
    const working = this.working();
    if (!head || !working) {
      this.error.set('La version courante ne peut pas être lue auprès de la passerelle.');
      return;
    }
    const content: ConfigContent = {
      typ: 'custody.config',
      v: 1,
      id: newObjectId(),
      signer: this.identity.session()!.signer,
      iat: nowSeconds(),
      seq: head.seq + 1,
      prev: head.hash,
      adminQuorum: Number(working.adminQuorum),
      admins: working.admins,
      users: working.users,
      groups: working.groups,
      networks: working.networks,
      accounts: working.accounts,
      workflows: working.workflows.map((workflow) => ({
        ...workflow,
        steps: workflow.steps.map((step) => ({ group: step.group, quorum: Number(step.quorum) })),
      })),
      maxIntentLifetime: Number(working.maxIntentLifetime),
    };
    this.pending.set({
      kind: 'freeze',
      content,
      summary: this.recap(content),
      label: 'Signer et figer cette version',
    });
  }

  protected approve(): void {
    const frozen = this.frozen()!;
    const content: ConfigApprovalContent = {
      typ: 'custody.config-approval',
      v: 1,
      id: newObjectId(),
      signer: this.identity.session()!.signer,
      iat: nowSeconds(),
      // L'empreinte approuvée est celle, calculée ici, de la version affichée.
      config: frozen.hash,
      seq: frozen.content.seq,
    };
    this.pending.set({
      kind: 'approval',
      content,
      summary: [
        ['Vous approuvez', `la version ${frozen.content.seq}`],
        ['Empreinte', frozen.hash],
        ['Ce qui change', this.changes().join(' ; ') || 'rien'],
        ...this.recap(frozen.content).slice(1),
      ],
      label: 'Signer mon approbation',
    });
  }

  private recap(content: ConfigContent): [string, string][] {
    return [
      ['Version', `${content.seq}, qui suit ${shorten(content.prev ?? '')}`],
      [
        'Administrateurs',
        `${content.admins.map((person) => person.id).join(', ')} — quorum ${content.adminQuorum}`,
      ],
      ['Utilisateurs', content.users.map((person) => person.id).join(', ') || 'aucun'],
      [
        'Groupes',
        content.groups.map((group) => `${group.id} : ${group.members.join(', ')}`).join(' ; ') ||
          'aucun',
      ],
      [
        'Comptes',
        content.accounts.map((account) => `${account.id} — ${account.address}`).join(' ; ') ||
          'aucun',
      ],
      [
        'Workflows',
        content.workflows
          .map((workflow) => `${workflow.id} : ${describeWorkflow(workflow)}`)
          .join(' ; ') || 'aucun',
      ],
    ];
  }

  protected async submit(signed: SignedResult): Promise<void> {
    const kind = this.pending()!.kind;
    this.pending.set(null);
    try {
      if (kind === 'freeze') {
        await this.api.freeze(this.id, signed.envelope);
      } else {
        await this.api.approve(this.id, signed.envelope);
      }
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
      return;
    }
    await this.load();
    await this.config.refresh();
  }

  protected async publish(): Promise<void> {
    try {
      this.draft.set(await this.api.publish(this.id));
      await this.config.refresh();
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }
}
