import { Component, OnDestroy, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import {
  ApiClient,
  ConfigService,
  DraftView,
  EnrolmentView,
  Task,
  describeError,
  formatTimestamp,
  shorten,
} from 'shared';
import { workingCopy } from './draft-model';

/** Libellés français des états d'un brouillon. */
export const DRAFT_STATUS: Record<DraftView['status'], string> = {
  EDITING: 'En cours de rédaction',
  FROZEN: "Figé, en attente d'approbation",
  PUBLISHED: 'Publié',
  OBSOLETE: 'Obsolète',
};

/**
 * Accueil de l'administrateur : ce qu'il a à approuver, les brouillons, les invitations et les
 * demandes d'enrôlement reçues.
 */
@Component({
  selector: 'designer-home',
  imports: [FormsModule, RouterLink],
  template: `
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
    <section class="panel">
      <h2>À approuver</h2>
      @for (task of tasks(); track task.draftId) {
        <p>
          <a [routerLink]="['/brouillons', task.draftId]" data-testid="to-approve"
            >Brouillon n° {{ task.draftId }} : à relire et approuver</a
          >
        </p>
      } @empty {
        <p class="muted" data-testid="nothing-to-approve">Rien à approuver.</p>
      }
    </section>

    <section class="panel">
      <h2>Brouillons</h2>
      <button type="button" (click)="newDraft()">
        Nouveau brouillon à partir de la version courante
      </button>
      <table>
        <thead>
          <tr>
            <th>N°</th>
            <th>Auteur</th>
            <th>État</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          @for (draft of drafts(); track draft.id) {
            <tr>
              <td>{{ draft.id }}</td>
              <td>{{ draft.author }}</td>
              <td>
                <span class="badge">{{ status[draft.status] }}</span>
                <span class="error">{{ draft.error }}</span>
              </td>
              <td><a [routerLink]="['/brouillons', draft.id]">Ouvrir</a></td>
            </tr>
          } @empty {
            <tr>
              <td colspan="4">Aucun brouillon.</td>
            </tr>
          }
        </tbody>
      </table>
    </section>

    <section class="panel">
      <h2>Inviter une personne</h2>
      <p>
        Le code est à remettre à la personne par un autre canal. Elle le saisit à sa première
        connexion ; sa demande d'enrôlement apparaît ensuite ci-dessous.
      </p>
      <form (ngSubmit)="invite()">
        <label
          >Identifiant de la personne
          <input name="invitee" [(ngModel)]="invitee" required pattern="[a-z0-9][a-z0-9._-]*"
        /></label>
        <button type="submit">Créer une invitation</button>
      </form>
      @for (invitation of invitations(); track invitation.code) {
        <p>
          Invitation pour <strong>{{ invitation.personId }}</strong> :
          <span class="mono" [attr.data-testid]="'invitation-' + invitation.personId">{{
            invitation.code
          }}</span>
        </p>
      }
    </section>

    <section class="panel">
      <h2>Demandes d'enrôlement reçues</h2>
      <table>
        <thead>
          <tr>
            <th>Identifiant</th>
            <th>Identifiant de la clé</th>
            <th>Reçue le</th>
          </tr>
        </thead>
        <tbody>
          @for (enrolment of enrolments(); track enrolment.id) {
            <tr>
              <td>{{ enrolment.personId }}</td>
              <td class="mono">{{ short(enrolment.keyIds[0], 16, 8) }}</td>
              <td>{{ date(enrolment.receivedAt) }}</td>
            </tr>
          } @empty {
            <tr>
              <td colspan="3">Aucune demande.</td>
            </tr>
          }
        </tbody>
      </table>
    </section>
  `,
})
export class HomePage implements OnDestroy {
  private readonly api = inject(ApiClient);
  private readonly config = inject(ConfigService);
  private readonly router = inject(Router);

  protected readonly tasks = signal<Task[]>([]);
  protected readonly drafts = signal<DraftView[]>([]);
  protected readonly enrolments = signal<EnrolmentView[]>([]);
  protected readonly invitations = signal<{ personId: string; code: string }[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly status = DRAFT_STATUS;
  protected readonly short = shorten;
  protected readonly date = formatTimestamp;
  protected invitee = '';
  private readonly timer = setInterval(() => void this.load(), 2000);

  constructor() {
    void this.load();
  }

  ngOnDestroy(): void {
    clearInterval(this.timer);
  }

  private async load(): Promise<void> {
    try {
      const [tasks, drafts, enrolments] = await Promise.all([
        this.api.tasks(),
        this.api.drafts(),
        this.api.enrolments(),
      ]);
      this.tasks.set(tasks.filter((task) => task.kind === 'APPROVE'));
      this.drafts.set(drafts);
      this.enrolments.set(enrolments);
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  protected async invite(): Promise<void> {
    try {
      const invitation = await this.api.invite(this.invitee.trim());
      this.invitations.update((list) => [...list, invitation]);
      this.invitee = '';
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  /** Un brouillon part toujours de la version courante, lue auprès de la passerelle. */
  protected async newDraft(): Promise<void> {
    try {
      const head = await this.config.refresh();
      if (!head) {
        throw new Error('La version courante ne peut pas être lue auprès de la passerelle.');
      }
      const draft = await this.api.createDraft(workingCopy(head.config));
      await this.router.navigate(['/brouillons', draft.id]);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }
}
