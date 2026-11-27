/** Schéma d'un workflow en briques. */
import { ApplicationRef, Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Account, Group, Network, Workflow } from 'shared';
import { WorkflowBuilder } from './workflow-builder';

const groups: Group[] = [
  { id: 'grp-a', name: 'Initiateurs', members: ['bruno'] },
  { id: 'grp-b', name: 'Contrôle', members: ['chloe'] },
  { id: 'grp-c', name: 'Direction', members: ['david', 'emma'] },
  { id: 'grp-send', name: 'Envoi', members: ['fanny'] },
  { id: 'grp-empty', name: 'Vide', members: [] },
];
const networks: Network[] = [
  {
    id: 'local',
    name: 'Nœud Ethereum local',
    chainId: 31337,
    maxFeePerGasWei: '1',
    maxPriorityFeePerGasWei: '1',
  },
];
const accounts: Account[] = [
  {
    id: 'acc-main',
    name: 'Compte principal',
    network: 'local',
    address: '0x' + '11'.repeat(20),
    keyRef: 'ref-' + '0'.repeat(32),
    active: true,
  },
];

function newWorkflow(): Workflow {
  return {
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
}

@Component({
  imports: [WorkflowBuilder],
  template: `<designer-workflow-builder
    [workflow]="workflow"
    [groups]="groups"
    [accounts]="accounts"
    [networks]="networks"
    [editable]="editable()"
    [revision]="revision()"
    [compareWith]="compareWith()"
    (changed)="changes = changes + 1"
  />`,
})
class Host {
  workflow = newWorkflow();
  groups = groups;
  accounts = accounts;
  networks = networks;
  editable = signal(true);
  revision = signal(0);
  compareWith = signal<Workflow | null>(null);
  changes = 0;
}

async function render(editable: boolean) {
  const fixture = TestBed.createComponent(Host);
  fixture.componentInstance.editable.set(editable);
  await fixture.whenStable();
  const page = fixture.nativeElement as HTMLElement;
  const line = () => page.querySelector('[data-testid=workflow-line]')!.textContent!.trim();
  const click = async (label: string, index = 0) => {
    const buttons = [...page.querySelectorAll('button')].filter(
      (element) => element.getAttribute('aria-label') === label || element.title === label,
    );
    buttons[index].click();
    await fixture.whenStable();
  };
  return { fixture, page, line, click, host: fixture.componentInstance };
}

/**
 * Un glisser-déposer tel que le navigateur le joue : départ, survol, dépôt, fin. L'environnement
 * de test n'a pas d'événement de glisser : des événements simples portent les mêmes noms.
 */
async function dragAndDrop(
  fixture: { whenStable(): Promise<unknown> },
  from: Element,
  to: Element,
): Promise<void> {
  const fire = (target: Element, type: string) =>
    target.dispatchEvent(new Event(type, { bubbles: true, cancelable: true }));
  fire(from, 'dragstart');
  fire(to, 'dragover');
  fire(to, 'drop');
  fire(from, 'dragend');
  await fixture.whenStable();
}

describe('Schéma de workflow', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [Host] }).compileComponents();
  });

  it('montre la chaîne entière : création, étapes, envoi, passerelle, compte', async () => {
    const { page, line } = await render(false);

    const bricks = [...page.querySelectorAll('.brick .brick-kind')].map((kind) =>
      kind.textContent!.trim(),
    );
    expect(bricks).toEqual([
      'Création',
      'Étape 1 · validation',
      'Étape 2 · validation',
      'Envoi',
      'Passerelle de signature',
    ]);
    expect(page.querySelector('[data-testid=brick-step-1]')!.textContent).toContain(
      '2 validations sur 2',
    );
    expect(page.querySelector('[data-testid=brick-step-1]')!.textContent).toContain('david');
    expect(page.querySelector('.brick.chain')!.textContent).toContain('Compte principal');
    expect(line()).toBe('grp-a×1 → grp-b×1 → grp-c×2 → grp-send');
    expect(page.querySelector('[data-testid=workflow-signatures]')!.textContent).toContain(
      '5 signatures',
    );
    // En lecture : ni palette, ni champ, ni bouton.
    expect(page.querySelector('.palette')).toBeNull();
    expect(page.querySelectorAll('select, input, button')).toHaveLength(0);
  });

  it('insère, déplace et retire des étapes par les boutons, et prévient la page', async () => {
    const { line, click, host } = await render(true);

    await click("Insérer une étape avant l'étape 1");
    expect(line()).toBe('grp-a×1 → grp-a×1 → grp-b×1 → grp-c×2 → grp-send');
    await click("Placer l'étape plus tard", 0);
    expect(line()).toBe('grp-a×1 → grp-b×1 → grp-a×1 → grp-c×2 → grp-send');
    await click("Retirer l'étape", 1);
    await click('Ajouter « Direction » en dernière étape');
    expect(line()).toBe('grp-a×1 → grp-b×1 → grp-c×2 → grp-c×1 → grp-send');
    await click("Placer l'étape plus tôt", 2);
    expect(line()).toBe('grp-a×1 → grp-b×1 → grp-c×1 → grp-c×2 → grp-send');
    expect(host.changes).toBe(5);
  });

  it('reçoit les briques de la palette et déplace une étape par sa poignée', async () => {
    const { fixture, page, line } = await render(true);
    const chip = (group: string) => page.querySelector(`[data-testid=palette-wf-main-${group}]`)!;
    const at = (testid: string) => page.querySelector(`[data-testid=${testid}]`)!;

    // Un groupe sur un emplacement : une étape de plus, à cet endroit.
    await dragAndDrop(fixture, chip('grp-a'), at('slot-1'));
    expect(line()).toBe('grp-a×1 → grp-b×1 → grp-a×1 → grp-c×2 → grp-send');
    // Un groupe sur une brique : il en devient le groupe.
    await dragAndDrop(fixture, chip('grp-c'), at('brick-sender'));
    expect(line()).toBe('grp-a×1 → grp-b×1 → grp-a×1 → grp-c×2 → grp-c');
    // Une étape, par sa poignée, vers le premier emplacement.
    await dragAndDrop(fixture, at('grip-2'), at('slot-0'));
    expect(line()).toBe('grp-a×1 → grp-c×2 → grp-b×1 → grp-a×1 → grp-c');
    // Une étape déposée sur une brique : refusée, rien ne change.
    await dragAndDrop(fixture, at('grip-0'), at('brick-initiator'));
    expect(line()).toBe('grp-a×1 → grp-c×2 → grp-b×1 → grp-a×1 → grp-c');
  });

  it('signale un groupe vide ou plus petit que le quorum', async () => {
    const { fixture, page, host } = await render(true);
    host.workflow.steps[1].quorum = 3;
    host.workflow.steps[0].group = 'grp-empty';
    host.revision.set(1);
    await fixture.whenStable();

    const hints = [...page.querySelectorAll('.brick-hint')].map((hint) => hint.textContent!.trim());
    expect(hints).toEqual(['Groupe vide', "Le groupe n'a que 2 membres"]);
  });

  it('met en évidence, en relecture, ce qui diffère du workflow d’avant', async () => {
    const { page, host } = await render(false);
    const before = newWorkflow();
    before.steps[1].quorum = 1;
    before.senderGroup = 'grp-c';
    host.compareWith.set(before);
    await TestBed.inject(ApplicationRef).whenStable();

    const changed = [...page.querySelectorAll('.brick.changed .brick-kind')].map((kind) =>
      kind.textContent!.trim(),
    );
    expect(changed).toEqual(['Étape 2 · validation', 'Envoi']);
  });
});
