import { Component } from '@angular/core';
import { BrowserSupportPanel } from 'shared';

/** Page d'accueil du socle : dit où en est l'application et contrôle le navigateur. */
@Component({
  imports: [BrowserSupportPanel],
  selector: 'wallet-home',
  template: `
    <h2>Socle en place</h2>
    <p>
      Les écrans du wallet (première connexion, tâches, nouvelle transaction, validation, envoi,
      historique) arrivent au lot 5.
    </p>
    <fw-browser-support />
  `,
})
export class HomePage {}
