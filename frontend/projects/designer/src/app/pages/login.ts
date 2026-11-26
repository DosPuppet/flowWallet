import { Component, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { IdentityService, LoginForm } from 'shared';

/** Connexion d'un administrateur. Le concepteur n'est pas ouvert aux utilisateurs. */
@Component({
  selector: 'designer-login',
  imports: [LoginForm, RouterLink],
  template: `
    <fw-login-form (done)="opened()" />
    @if (wrongRole()) {
      <p class="error" role="alert">
        Le concepteur est réservé aux administrateurs. Les utilisateurs utilisent le wallet.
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
    if (this.identity.session()?.role !== 'ADMIN') {
      this.wrongRole.set(true);
      await this.identity.logout();
      return;
    }
    await this.router.navigateByUrl('/accueil');
  }
}
