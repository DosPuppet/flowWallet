import { Component, DestroyRef, effect, inject } from '@angular/core';
import { Router, RouterLink, RouterOutlet } from '@angular/router';
import { ConfigService, IdentityService, shorten } from 'shared';

/** Cadre du concepteur : bandeau, navigation, et rappel de la configuration courante. */
@Component({
  imports: [RouterOutlet, RouterLink],
  selector: 'designer-root',
  templateUrl: './app.html',
})
export class App {
  protected readonly title = 'Concepteur de workflows';
  protected readonly identity = inject(IdentityService);
  protected readonly config = inject(ConfigService);
  private readonly router = inject(Router);
  protected readonly short = shorten;

  constructor() {
    void this.config.refresh();
    // La version courante peut changer pendant qu'une page reste ouverte : elle est relue régulièrement.
    const timer = setInterval(() => void this.config.refresh(), 5000);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
    // Session perdue : retour à la connexion.
    effect(() => {
      if (this.identity.session() === null && this.identity.identity()) {
        const url = this.router.url;
        if (
          !['/connexion', '/premiere-connexion', '/ma-cle', '/initialisation', '/'].includes(url)
        ) {
          void this.router.navigateByUrl('/connexion');
        }
      }
    });
  }

  protected async logout(): Promise<void> {
    await this.identity.logout();
    await this.router.navigateByUrl('/connexion');
  }
}
