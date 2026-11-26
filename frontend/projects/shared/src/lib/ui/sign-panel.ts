import { Component, computed, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SignedContent, encodeContent } from '../protocol/objects';
import { IdentityService, SignedResult } from '../session/identity.service';
import { describeError } from './messages';

/**
 * « Ce que vous allez signer » : montre un contenu, demande le mot de passe, signe.
 *
 * Tout acte qui compte passe par ce composant. Il affiche un résumé lisible, puis le texte exact
 * du contenu : ce sont ces octets-là, et aucun autre, qui sont signés. Le mot de passe est
 * redemandé à chaque signature ; la clé n'est déverrouillée que le temps de signer.
 */
@Component({
  selector: 'fw-sign-panel',
  imports: [FormsModule],
  template: `
    <section class="sign-panel">
      <h3>Ce que vous allez signer</h3>
      <dl>
        @for (line of summary(); track line[0]) {
          <dt>{{ line[0] }}</dt>
          <dd>{{ line[1] }}</dd>
        }
      </dl>
      <details>
        <summary>Contenu exact qui sera signé</summary>
        <pre class="signed-text">{{ text() }}</pre>
      </details>
      <form (ngSubmit)="sign()">
        <label>
          Mot de passe de votre clé
          <input
            type="password"
            name="password"
            [(ngModel)]="password"
            autocomplete="current-password"
            required
          />
        </label>
        <button type="submit" [disabled]="busy() || !password">{{ label() }}</button>
        <button type="button" class="secondary" (click)="cancelled.emit()">Renoncer</button>
      </form>
      @if (error()) {
        <p class="error" role="alert">{{ error() }}</p>
      }
    </section>
  `,
})
export class SignPanel {
  private readonly identity = inject(IdentityService);

  /** Le contenu à signer. */
  readonly content = input.required<SignedContent>();
  /** Résumé lisible : libellé, valeur. */
  readonly summary = input<[string, string][]>([]);
  /** Libellé du bouton. */
  readonly label = input('Signer');
  /** L'objet signé, prêt à être envoyé. */
  readonly signed = output<SignedResult>();
  readonly cancelled = output<void>();

  /** Les octets qui seront signés : calculés une fois, affichés tels quels, signés tels quels. */
  private readonly payload = computed(() => encodeContent(this.content()));
  protected readonly text = computed(() => new TextDecoder().decode(this.payload()));

  protected password = '';
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected async sign(): Promise<void> {
    this.busy.set(true);
    this.error.set(null);
    try {
      const result = await this.identity.sign(this.content(), this.payload(), this.password);
      this.password = '';
      this.signed.emit(result);
    } catch (failure) {
      this.error.set(describeError(failure));
    } finally {
      this.busy.set(false);
    }
  }
}
