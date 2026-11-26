import { Component, inject, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { shorten } from '../protocol/amounts';
import { IdentityService } from '../session/identity.service';
import { describeError } from './messages';

/**
 * Connexion : la personne déverrouille sa clé, qui signe le défi du serveur. Aucun mot de passe
 * ne part vers le serveur.
 */
@Component({
  selector: 'fw-login-form',
  imports: [FormsModule],
  template: `
    <section class="panel">
      <h2>Connexion</h2>
      @if (identity.identity(); as local) {
        <p>
          Identité de ce navigateur : <strong>{{ local.personId }}</strong>
          <span class="mono muted" title="Identifiant de la clé">({{ short(local.kid) }})</span>
        </p>
        <form (ngSubmit)="login()">
          <label
            >Mot de passe de votre clé
            <input
              type="password"
              name="password"
              [(ngModel)]="password"
              required
              autocomplete="current-password"
          /></label>
          <button type="submit" [disabled]="busy() || !password">Se connecter</button>
        </form>
      }
      @if (error()) {
        <p class="error" role="alert">{{ error() }}</p>
      }
    </section>
  `,
})
export class LoginForm {
  protected readonly identity = inject(IdentityService);
  /** Émis quand la session est ouverte. */
  readonly done = output<void>();

  protected password = '';
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly short = shorten;

  protected async login(): Promise<void> {
    this.busy.set(true);
    this.error.set(null);
    try {
      await this.identity.login(this.password);
      this.password = '';
      this.done.emit();
    } catch (failure) {
      this.error.set(describeError(failure));
    } finally {
      this.busy.set(false);
    }
  }
}
