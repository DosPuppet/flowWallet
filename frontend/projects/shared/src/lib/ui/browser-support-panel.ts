import { Component } from '@angular/core';
import { checkBrowserSupport, isBrowserSupported } from '../crypto/browser-support';

/**
 * Encadré « contrôle du navigateur » : dit si le navigateur permet de garder une clé et de
 * signer. Commun au wallet et au concepteur.
 */
@Component({
  selector: 'fw-browser-support',
  template: `
    <section class="panel" [class.ko]="!supported">
      <h3>Contrôle du navigateur</h3>
      <ul>
        @for (check of checks; track check.label) {
          <li [class.ok]="check.ok" [class.ko]="!check.ok">
            {{ check.ok ? '✓' : '✗' }} {{ check.label }}
          </li>
        }
      </ul>
      <p>{{ supported ? 'Ce navigateur convient.' : 'Ce navigateur ne permet pas de signer.' }}</p>
    </section>
  `,
  styles: `
    .panel {
      background: #fff;
      border: 1px solid var(--line, #d9dee5);
      border-radius: 6px;
      padding: 0.75rem 1rem;
    }
    h3 {
      margin: 0 0 0.5rem;
      font-size: 1rem;
    }
    ul {
      list-style: none;
      margin: 0;
      padding: 0;
    }
    li.ok {
      color: var(--ok, #1a7f37);
    }
    li.ko {
      color: var(--ko, #b42318);
    }
  `,
})
export class BrowserSupportPanel {
  private readonly support = checkBrowserSupport();

  protected readonly supported = isBrowserSupported(this.support);

  protected readonly checks = [
    { label: 'Origine sécurisée (HTTPS ou localhost)', ok: this.support.secureContext },
    { label: 'Cryptographie du navigateur (WebCrypto)', ok: this.support.webCrypto },
    { label: 'Stockage local (IndexedDB)', ok: this.support.indexedDb },
  ];
}
