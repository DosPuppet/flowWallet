import { Component, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { BrowserSupportPanel, IdentityService, KeySetup, LocalIdentity } from 'shared';

/** Première connexion : créer ou importer sa clé, déposer sa demande d'enrôlement. */
@Component({
  selector: 'wallet-first-connection',
  imports: [KeySetup, BrowserSupportPanel, RouterLink],
  template: `
    @if (alreadyThere(); as local) {
      <p class="panel">
        Ce navigateur garde déjà la clé de <strong>{{ local.personId }}</strong>.
        <a routerLink="/connexion">Se connecter</a> ou <a routerLink="/ma-cle">voir ma clé</a>.
      </p>
    } @else {
      <fw-key-setup (done)="done($event.enrolled)" />
    }
    <fw-browser-support />
  `,
})
export class FirstConnectionPage {
  private readonly identity = inject(IdentityService);
  private readonly router = inject(Router);

  /**
   * L'identité que le navigateur gardait à l'ouverture de la page. Elle est lue une seule fois :
   * celle qui se crée ici ne doit pas faire disparaître le parcours en cours.
   */
  protected readonly alreadyThere = signal<LocalIdentity | null>(null);

  constructor() {
    void this.identity.ready.then(() => this.alreadyThere.set(this.identity.identity() ?? null));
  }

  protected done(enrolled: boolean): void {
    // Une clé importée est supposée déjà inscrite : on peut se connecter tout de suite.
    if (!enrolled) {
      void this.router.navigateByUrl('/connexion');
    }
  }
}
