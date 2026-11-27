import { NgTemplateOutlet } from '@angular/common';
import { Component, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Account, Group, Network, Workflow, shorten } from 'shared';
import {
  describeWorkflow,
  insertStep,
  moveStepToSlot,
  signaturesNeeded,
} from '../pages/draft-model';

/** Ce que l'on fait glisser : un groupe de la palette, ou une étape du schéma. */
type Dragged = { group: string } | { step: number };

/** Brique qui reçoit un groupe : création, envoi, ou une étape par son rang. */
type Target = 'initiator' | 'sender' | number;

/**
 * Schéma d'un workflow, en briques : création → étapes de validation → envoi → passerelle.
 *
 * En édition, les groupes de la palette se glissent dans le schéma : sur un emplacement « + »,
 * ils y insèrent une étape ; sur une brique, ils en changent le groupe. Une étape se déplace par
 * sa poignée, ou par ses boutons. Tout ce que permet le glisser-déposer se fait aussi au clavier
 * et à la souris sans glisser : palette (« + »), emplacements, listes, boutons.
 *
 * Le workflow est modifié sur place, comme le reste du document de travail ; `changed` prévient
 * la page. Les indications affichées (groupe vide, quorum supérieur au nombre de membres) aident
 * la saisie ; la règle, elle, est vérifiée par la passerelle quand la version est figée.
 *
 * En lecture (`editable` faux), le même schéma montre une version signée, relue dans le navigateur.
 */
@Component({
  selector: 'designer-workflow-builder',
  imports: [FormsModule, NgTemplateOutlet],
  templateUrl: './workflow-builder.html',
})
export class WorkflowBuilder {
  readonly workflow = input.required<Workflow>();
  readonly groups = input.required<Group[]>();
  readonly accounts = input<Account[]>([]);
  readonly networks = input<Network[]>([]);
  readonly editable = input(false);
  /**
   * Numéro de révision du document de travail. Le workflow et les groupes sont modifiés sur
   * place : sans une entrée qui change, le schéma ne se redessinerait pas quand la page modifie
   * un groupe (membres cochés, groupe retiré). La page l'incrémente à chaque modification.
   */
  readonly revision = input(0);
  /** En lecture : le workflow d'avant. Les briques qui en diffèrent sont mises en évidence. */
  readonly compareWith = input<Workflow | null>(null);
  readonly changed = output<void>();

  protected readonly dragging = signal<Dragged | null>(null);
  /** Emplacement ou brique survolé pendant un glisser, pour le mettre en évidence. */
  protected readonly over = signal<string | null>(null);

  protected readonly describe = describeWorkflow;
  protected readonly signatures = signaturesNeeded;
  protected readonly short = shorten;

  protected group(id: string): Group | undefined {
    return this.groups().find((group) => group.id === id);
  }

  protected groupName(id: string): string {
    return this.group(id)?.name ?? id;
  }

  protected members(id: string): string[] {
    return this.group(id)?.members ?? [];
  }

  protected account(): Account | undefined {
    return this.accounts().find((account) => account.id === this.workflow().account);
  }

  protected networkName(id: string): string {
    return this.networks().find((network) => network.id === id)?.name ?? id;
  }

  /** Indication de saisie pour une brique : groupe inconnu, vide, ou trop petit pour le quorum. */
  protected hint(groupId: string, quorum = 1): string | null {
    const group = this.group(groupId);
    if (!group) {
      return groupId ? `Groupe ${groupId} absent de la version` : 'Choisissez un groupe';
    }
    if (group.members.length === 0) {
      return 'Groupe vide';
    }
    if (Number(quorum) > group.members.length) {
      return `Le groupe n'a que ${group.members.length} membre${group.members.length > 1 ? 's' : ''}`;
    }
    return null;
  }

  /** L'étape que l'on est en train de déplacer. */
  protected lifted(index: number): boolean {
    const dragged = this.dragging();
    return !!dragged && 'step' in dragged && dragged.step === index;
  }

  /** Nom du « + » d'un emplacement : le dernier ajoute, les autres insèrent. */
  protected slotLabel(at: number): string {
    return at === this.workflow().steps.length
      ? 'Ajouter une étape'
      : `Insérer une étape avant l'étape ${at + 1}`;
  }

  /** Vrai si cette partie diffère du workflow d'avant (`compareWith`). */
  protected differs(part: 'initiator' | 'sender' | 'account' | number): boolean {
    const before = this.compareWith();
    if (!before) {
      return false;
    }
    const now = this.workflow();
    if (part === 'initiator') {
      return before.initiatorGroup !== now.initiatorGroup;
    }
    if (part === 'sender') {
      return before.senderGroup !== now.senderGroup;
    }
    if (part === 'account') {
      return before.account !== now.account;
    }
    const old = before.steps[part];
    return !old || old.group !== now.steps[part].group || old.quorum !== now.steps[part].quorum;
  }

  // --- Modifications ---------------------------------------------------------------------------

  protected edited(): void {
    this.changed.emit();
  }

  protected append(group: string): void {
    insertStep(this.workflow(), this.workflow().steps.length, group);
    this.edited();
  }

  protected insert(at: number): void {
    insertStep(this.workflow(), at, this.groups()[0]?.id ?? '');
    this.edited();
  }

  protected remove(index: number): void {
    this.workflow().steps.splice(index, 1);
    this.edited();
  }

  /** Avance (-1) ou recule (+1) une étape d'un rang. */
  protected shift(index: number, offset: -1 | 1): void {
    moveStepToSlot(this.workflow(), index, offset < 0 ? index - 1 : index + 2);
    this.edited();
  }

  // --- Glisser-déposer -------------------------------------------------------------------------

  protected startDrag(event: DragEvent, dragged: Dragged): void {
    this.dragging.set(dragged);
    // Sans donnée, certains navigateurs ne commencent pas le glisser.
    event.dataTransfer?.setData('text/plain', 'group' in dragged ? dragged.group : 'étape');
    if (event.dataTransfer) {
      event.dataTransfer.effectAllowed = 'move';
    }
  }

  protected endDrag(): void {
    this.dragging.set(null);
    this.over.set(null);
  }

  /** Un emplacement accepte un groupe (nouvelle étape) ou une étape (déplacement). */
  protected overSlot(event: DragEvent, at: number): void {
    if (this.dragging()) {
      event.preventDefault();
      this.over.set(`slot-${at}`);
    }
  }

  protected dropOnSlot(event: DragEvent, at: number): void {
    const dragged = this.dragging();
    if (!dragged) {
      return;
    }
    event.preventDefault();
    if ('group' in dragged) {
      insertStep(this.workflow(), at, dragged.group);
    } else {
      moveStepToSlot(this.workflow(), dragged.step, at);
    }
    this.endDrag();
    this.edited();
  }

  /** Une brique n'accepte qu'un groupe : il remplace le sien. */
  protected overBrick(event: DragEvent, target: Target): void {
    const dragged = this.dragging();
    if (dragged && 'group' in dragged) {
      event.preventDefault();
      this.over.set(`brick-${target}`);
    }
  }

  protected dropOnBrick(event: DragEvent, target: Target): void {
    const dragged = this.dragging();
    if (!dragged || !('group' in dragged)) {
      return;
    }
    event.preventDefault();
    const workflow = this.workflow();
    if (target === 'initiator') {
      workflow.initiatorGroup = dragged.group;
    } else if (target === 'sender') {
      workflow.senderGroup = dragged.group;
    } else {
      workflow.steps[target].group = dragged.group;
    }
    this.endDrag();
    this.edited();
  }

  protected leave(key: string): void {
    if (this.over() === key) {
      this.over.set(null);
    }
  }
}
