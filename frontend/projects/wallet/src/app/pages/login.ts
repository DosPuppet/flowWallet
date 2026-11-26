import { Component, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { IdentityService, LoginForm } from 'shared';

/** Connexion d'un utilisateur. Le wallet n'est pas ouvert aux administrateurs. */
@Component({
  selector: 'wallet-login',
  imports: [LoginForm, RouterLink],
  template: `
    <fw-login-form (done)="opened()" />
    @if (wrongRole()) {
      <p class="error" role="alert">
        Le wallet est réservé aux utilisateurs. Les administrateurs utilisent le concepteur.
      </p>
    }
    <p><a routerLink="/ma-cle">Ma clé</a></p>
  `,
})
export class LoginPage {
  private readonly identity = inject(IdentityService);
  private readonly router = inject(Router);
  protected readonly wrongRole = signal(false);

  protected async opened(): Promise<void> {
    if (this.identity.session()?.role !== 'USER') {
      this.wrongRole.set(true);
      await this.identity.logout();
      return;
    }
    await this.router.navigateByUrl('/taches');
  }
}
