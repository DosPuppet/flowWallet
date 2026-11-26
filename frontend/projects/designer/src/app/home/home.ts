import { Component } from '@angular/core';
import { BrowserSupportPanel } from 'shared';

/** Page d'accueil du socle : dit où en est l'application et contrôle le navigateur. */
@Component({
  imports: [BrowserSupportPanel],
  selector: 'designer-home',
  template: `
    <h2>Socle en place</h2>
    <p>
      Les écrans du concepteur (utilisateurs, groupes, éditeur d'étapes, comptes, publication des
      versions) arrivent au lot 6.
    </p>
    <fw-browser-support />
  `,
})
export class HomePage {}
