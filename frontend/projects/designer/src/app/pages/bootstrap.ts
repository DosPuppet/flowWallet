import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import {
  ApiClient,
  ApiError,
  BootstrapState,
  ConfigContent,
  ConfigService,
  EnrolmentView,
  IdentityService,
  SignPanel,
  SignedResult,
  describeError,
  newObjectId,
  nowSeconds,
  shorten,
} from 'shared';

/** Une demande d'enrôlement, candidate à la liste des administrateurs. */
interface Candidate {
  enrolment: EnrolmentView;
  name: string;
  selected: boolean;
}

/**
 * Initialisation : composer et signer la version initiale de la configuration.
 *
 * Cette version ne déclare que les administrateurs et leur quorum. Son empreinte est l'ancre de
 * confiance : elle doit être inscrite à la main dans la passerelle par l'exploitant. Tant que ce
 * n'est pas fait, la passerelle refuse la version et le système reste « proposé ».
 */
@Component({
  selector: 'designer-bootstrap',
  imports: [FormsModule, SignPanel, RouterLink],
  template: `
    <h2>Initialisation</h2>
    @if (state(); as current) {
      @if (current.state === 'INITIALIZED') {
        <p class="panel ok" data-testid="initialized">
          Le système est initialisé. <a routerLink="/connexion">Se connecter</a>
        </p>
      } @else {
        @if (current.state === 'PROPOSED') {
          <section class="panel">
            <h3>Version initiale proposée</h3>
            <p>Empreinte à inscrire comme ancre de la passerelle, puis relancer la passerelle :</p>
            <p class="mono" data-testid="anchor">{{ current.anchor }}</p>
            <p class="warn">Réponse de la passerelle : {{ current.gatewayError }}</p>
            <button type="button" [disabled]="!envelope()" (click)="retry()">
              Proposer de nouveau
            </button>
          </section>
        }
        @if (!identity.identity()) {
          <p class="panel">
            Créez d'abord votre clé : <a routerLink="/premiere-connexion">première connexion</a>.
          </p>
        } @else if (content()) {
          <fw-sign-panel
            [content]="content()!"
            [summary]="summary()"
            label="Signer la version initiale"
            (signed)="submit($event)"
            (cancelled)="content.set(null)"
          />
        } @else {
          <section class="panel">
            <h3>Composer la version initiale</h3>
            <form (ngSubmit)="loadEnrolments()">
              <label
                >Code d'initialisation
                <input type="password" name="code" [(ngModel)]="code" required
              /></label>
              <button type="submit" class="secondary">Charger les demandes d'enrôlement</button>
            </form>
            @if (candidates().length > 0) {
              <table>
                <thead>
                  <tr>
                    <th>Administrateur</th>
                    <th>Identifiant</th>
                    <th>Nom</th>
                    <th>Identifiant de la clé</th>
                  </tr>
                </thead>
                <tbody>
                  @for (candidate of candidates(); track candidate.enrolment.id) {
                    <tr>
                      <td>
                        <input
                          type="checkbox"
                          [attr.name]="'admin-' + candidate.enrolment.personId"
                          [(ngModel)]="candidate.selected"
                        />
                      </td>
                      <td>{{ candidate.enrolment.personId }}</td>
                      <td>
                        <input
                          [attr.name]="'name-' + candidate.enrolment.personId"
                          [(ngModel)]="candidate.name"
                        />
                      </td>
                      <td class="mono">{{ short(candidate.enrolment.keyIds[0]) }}</td>
                    </tr>
                  }
                </tbody>
              </table>
              <label
                >Nombre d'approbations exigé pour changer la configuration
                <input type="number" name="quorum" min="1" [(ngModel)]="quorum"
              /></label>
              <button type="button" (click)="compose()">Relire avant de signer</button>
            }
          </section>
        }
      }
    }
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
  `,
})
export class BootstrapPage {
  private static readonly PENDING = 'flowwallet.bootstrap';
  private readonly api = inject(ApiClient);
  private readonly config = inject(ConfigService);
  protected readonly identity = inject(IdentityService);

  protected readonly state = signal<BootstrapState | null>(null);
  protected readonly candidates = signal<Candidate[]>([]);
  protected readonly content = signal<ConfigContent | null>(null);
  protected readonly summary = signal<[string, string][]>([]);
  protected readonly error = signal<string | null>(null);
  /** La version signée et le code, gardés le temps de l'onglet pour pouvoir la proposer de nouveau. */
  protected readonly envelope = signal<{ envelope: string; code: string } | null>(
    BootstrapPage.restore(),
  );

  protected code = '';
  protected quorum = 2;
  protected readonly short = shorten;

  constructor() {
    void this.refresh();
  }

  private static restore(): { envelope: string; code: string } | null {
    const stored = sessionStorage.getItem(BootstrapPage.PENDING);
    return stored ? (JSON.parse(stored) as { envelope: string; code: string }) : null;
  }

  private async refresh(): Promise<void> {
    try {
      await this.identity.ready;
      this.state.set(await this.api.bootstrapState());
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  protected async loadEnrolments(): Promise<void> {
    this.error.set(null);
    try {
      const latest = new Map<string, EnrolmentView>();
      for (const enrolment of (await this.api.enrolments(this.code)).reverse()) {
        latest.set(enrolment.personId, enrolment);
      }
      const me = this.identity.identity()?.personId;
      this.candidates.set(
        [...latest.values()].map((enrolment) => ({
          enrolment,
          name: enrolment.personId,
          selected: enrolment.personId === me,
        })),
      );
    } catch (failure) {
      // Ici, personne n'a de session : un accès refusé veut dire que le code n'est pas le bon.
      const wrongCode = failure instanceof ApiError && failure.code === 'API_UNAUTHORIZED';
      this.error.set(wrongCode ? "Code d'initialisation incorrect." : describeError(failure));
    }
  }

  protected compose(): void {
    const admins = this.candidates().filter((candidate) => candidate.selected);
    const me = this.identity.identity()!.personId;
    if (!admins.some((candidate) => candidate.enrolment.personId === me)) {
      this.error.set(
        'Vous devez figurer parmi les administrateurs : la version initiale est signée par l’un d’eux.',
      );
      return;
    }
    this.error.set(null);
    this.summary.set([
      [
        'Administrateurs',
        admins.map((candidate) => `${candidate.name} (${candidate.enrolment.personId})`).join(', '),
      ],
      ['Approbations exigées', String(this.quorum)],
      ['Comptes et workflows', 'aucun : ils viendront par une version approuvée'],
    ]);
    this.content.set({
      typ: 'custody.config',
      v: 1,
      id: newObjectId(),
      signer: me,
      iat: nowSeconds(),
      seq: 0,
      prev: null,
      adminQuorum: this.quorum,
      admins: admins.map((candidate) => ({
        id: candidate.enrolment.personId,
        name: candidate.name,
        keys: candidate.enrolment.keys,
      })),
      users: [],
      groups: [],
      networks: [],
      accounts: [],
      workflows: [],
      maxIntentLifetime: 86400,
    });
  }

  protected async submit(signed: SignedResult): Promise<void> {
    const pending = { envelope: signed.envelope, code: this.code };
    sessionStorage.setItem(BootstrapPage.PENDING, JSON.stringify(pending));
    this.envelope.set(pending);
    this.content.set(null);
    await this.retry();
  }

  /** Propose la version signée au serveur, qui la présente à la passerelle. */
  protected async retry(): Promise<void> {
    const pending = this.envelope();
    if (!pending) {
      return;
    }
    this.error.set(null);
    try {
      const state = await this.api.bootstrap(pending.envelope, pending.code);
      this.state.set(state);
      if (state.state === 'INITIALIZED') {
        sessionStorage.removeItem(BootstrapPage.PENDING);
        this.envelope.set(null);
        await this.config.refresh();
      }
    } catch (failure) {
      this.error.set(describeError(failure));
      await this.refresh();
    }
  }
}
