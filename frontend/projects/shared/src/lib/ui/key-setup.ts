import { Component, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiClient } from '../api/api-client';
import { utf8 } from '../crypto/bytes';
import { CreatedKeyFile } from '../crypto/key-file';
import { kidOf } from '../crypto/keys';
import { EnrolmentContent, encodeContent, newObjectId, nowSeconds } from '../protocol/objects';
import { IdentityService } from '../session/identity.service';
import { describeError } from './messages';

/**
 * Première connexion : créer sa clé (ou importer un fichier de clé), puis déposer une demande
 * d'enrôlement.
 *
 * La clé est créée dans le navigateur et n'en sort que chiffrée, dans le fichier d'export. Cet
 * export est obligatoire : on ne peut pas continuer sans l'avoir téléchargé, parce que la clé
 * n'existe nulle part ailleurs que dans ce navigateur.
 */
@Component({
  selector: 'fw-key-setup',
  imports: [FormsModule],
  template: `
    <section class="panel">
      <h2>Première connexion</h2>
      @switch (step()) {
        @case ('choose') {
          <p>
            Votre clé de signature est créée dans ce navigateur. Elle est protégée par un mot de
            passe que vous seul connaissez, et qui vous sera demandé à chaque signature.
          </p>
          <form (ngSubmit)="create()">
            <label
              >Votre identifiant
              <input name="personId" [(ngModel)]="personId" required pattern="[a-z0-9][a-z0-9._-]*"
            /></label>
            <label
              >{{ invitationLabel() }} <input name="invitation" [(ngModel)]="invitation" required
            /></label>
            <label
              >Mot de passe
              <input
                type="password"
                name="password"
                [(ngModel)]="password"
                required
                minlength="8"
                autocomplete="new-password"
            /></label>
            <label
              >Mot de passe, à nouveau
              <input
                type="password"
                name="confirmation"
                [(ngModel)]="confirmation"
                required
                autocomplete="new-password"
            /></label>
            <button type="submit" [disabled]="busy()">Créer ma clé</button>
          </form>
          <h3>Vous avez déjà un fichier de clé ?</h3>
          <form (ngSubmit)="importFile()">
            <label
              >Votre identifiant <input name="importPersonId" [(ngModel)]="personId" required
            /></label>
            <label
              >Fichier de clé
              <input
                type="file"
                name="keyFile"
                accept=".json,application/json"
                (change)="chooseFile($event)"
                required
            /></label>
            <label
              >Mot de passe du fichier
              <input
                type="password"
                name="importPassword"
                [(ngModel)]="importPassword"
                required
                autocomplete="current-password"
            /></label>
            <button type="submit" [disabled]="busy() || !file">Importer ce fichier</button>
          </form>
        }
        @case ('export') {
          <p>Votre clé est créée. Identifiant de la clé, à communiquer à un administrateur :</p>
          <p class="mono" data-testid="key-id">{{ kid() }}</p>
          <p>
            <strong>Téléchargez maintenant votre fichier de clé et conservez-le.</strong> Sans ce
            fichier et son mot de passe, la clé est perdue si ce navigateur est réinitialisé.
          </p>
          <a
            [href]="downloadUrl()"
            [download]="personId + '.keyfile.json'"
            class="button"
            (click)="downloaded.set(true)"
          >
            Télécharger mon fichier de clé
          </a>
          <button type="button" [disabled]="!downloaded() || busy()" (click)="finish()">
            J'ai conservé mon fichier
          </button>
        }
        @case ('enrol') {
          <p>
            Votre clé est rangée dans ce navigateur, mais la demande d'enrôlement n'a pas été
            acceptée.
          </p>
          <form (ngSubmit)="enrol()">
            <label
              >{{ invitationLabel() }}
              <input name="invitationRetry" [(ngModel)]="invitation" required
            /></label>
            <label
              >Mot de passe de votre clé
              <input type="password" name="passwordRetry" [(ngModel)]="password" required
            /></label>
            <button type="submit" [disabled]="busy()">Déposer ma demande</button>
          </form>
        }
        @case ('done') {
          <p class="ok">
            Votre demande d'enrôlement est déposée. Un administrateur doit inscrire votre clé dans
            la configuration avant que vous puissiez vous connecter.
          </p>
        }
      }
      @if (error()) {
        <p class="error" role="alert">{{ error() }}</p>
      }
    </section>
  `,
})
export class KeySetup {
  private readonly identity = inject(IdentityService);
  private readonly api = inject(ApiClient);

  readonly invitationLabel = input("Code d'invitation");
  /** Émis quand une identité est rangée dans le navigateur ; `enrolled` dit si une demande a été déposée. */
  readonly done = output<{ enrolled: boolean }>();

  protected readonly step = signal<'choose' | 'export' | 'enrol' | 'done'>('choose');
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly downloaded = signal(false);
  protected readonly kid = signal('');
  protected readonly downloadUrl = signal('');

  protected personId = '';
  protected invitation = '';
  protected password = '';
  protected confirmation = '';
  protected importPassword = '';
  protected file: File | null = null;
  private created: CreatedKeyFile | null = null;

  private async guarded(action: () => Promise<void>): Promise<void> {
    this.busy.set(true);
    this.error.set(null);
    try {
      await action();
    } catch (failure) {
      this.error.set(describeError(failure));
    } finally {
      this.busy.set(false);
    }
  }

  protected create(): Promise<void> {
    return this.guarded(async () => {
      if (this.password !== this.confirmation) {
        throw new Error('Les deux mots de passe ne sont pas identiques.');
      }
      this.created = await this.identity.createKey(this.password);
      this.kid.set(await kidOf(this.created.key.pub));
      this.downloadUrl.set(
        `data:application/json;base64,${btoa(new TextDecoder().decode(this.created.file))}`,
      );
      this.step.set('export');
    });
  }

  /** Après l'export : la clé est rangée dans le navigateur, puis la demande d'enrôlement part. */
  protected finish(): Promise<void> {
    return this.guarded(async () => {
      await this.identity.adopt(this.personId, this.created!.file, this.password);
      this.step.set('enrol');
      await this.enrolNow();
    });
  }

  protected enrol(): Promise<void> {
    return this.guarded(() => this.enrolNow());
  }

  private async enrolNow(): Promise<void> {
    const content: EnrolmentContent = {
      typ: 'custody.enrolment',
      v: 1,
      id: newObjectId(),
      signer: this.personId,
      iat: nowSeconds(),
      invitation: this.invitation,
      keys: [this.identity.identity()!.key],
    };
    const signed = await this.identity.sign(content, encodeContent(content), this.password);
    await this.api.enrol(signed.envelope);
    this.password = '';
    this.confirmation = '';
    this.step.set('done');
    this.done.emit({ enrolled: true });
  }

  protected chooseFile(event: Event): void {
    this.file = (event.target as HTMLInputElement).files?.[0] ?? null;
  }

  protected importFile(): Promise<void> {
    return this.guarded(async () => {
      await this.identity.adopt(this.personId, utf8(await this.file!.text()), this.importPassword);
      this.importPassword = '';
      this.done.emit({ enrolled: false });
    });
  }
}
