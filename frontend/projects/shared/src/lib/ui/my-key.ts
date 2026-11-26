import { Component, computed, inject, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { IdentityService } from '../session/identity.service';

/**
 * « Ma clé » : ce que ce navigateur garde de la personne, le fichier d'export, et le retrait de
 * la clé de ce navigateur.
 */
@Component({
  selector: 'fw-my-key',
  imports: [FormsModule],
  template: `
    <section class="panel">
      <h2>Ma clé</h2>
      @if (identity.identity(); as local) {
        <dl>
          <dt>Identifiant</dt>
          <dd>{{ local.personId }}</dd>
          <dt>Identifiant de la clé</dt>
          <dd class="mono" data-testid="key-id">{{ local.kid }}</dd>
          <dt>Clé publique</dt>
          <dd class="mono">{{ local.key.pub }}</dd>
          <dt>Algorithme</dt>
          <dd>{{ local.key.alg }} (ECDSA P-256)</dd>
        </dl>
        <p>
          La clé privée est rangée dans ce navigateur, chiffrée par votre mot de passe. Elle n'est
          connue d'aucun serveur.
        </p>
        <a [href]="downloadUrl()" [download]="local.personId + '.keyfile.json'" class="button"
          >Télécharger mon fichier de clé</a
        >
        <h3>Retirer la clé de ce navigateur</h3>
        <p>Sans votre fichier de clé et son mot de passe, elle sera perdue.</p>
        <label class="inline"
          ><input type="checkbox" [(ngModel)]="confirmed" /> J'ai conservé mon fichier de clé</label
        >
        <button type="button" class="danger" [disabled]="!confirmed" (click)="forget()">
          Retirer la clé
        </button>
      } @else {
        <p>Aucune clé n'est rangée dans ce navigateur.</p>
      }
    </section>
  `,
})
export class MyKey {
  protected readonly identity = inject(IdentityService);
  /** Émis quand la clé a été retirée du navigateur. */
  readonly removed = output<void>();

  protected confirmed = false;
  protected readonly busy = signal(false);
  protected readonly downloadUrl = computed(() => {
    const local = this.identity.identity();
    return local ? `data:application/json;base64,${btoa(local.file)}` : '';
  });

  protected async forget(): Promise<void> {
    await this.identity.logout();
    await this.identity.forget();
    this.removed.emit();
  }
}
