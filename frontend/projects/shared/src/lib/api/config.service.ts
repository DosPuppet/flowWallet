import { Injectable, inject, signal } from '@angular/core';
import { ConfigSnapshot, GatewayReader } from './gateway-reader';

/**
 * La version courante de la configuration, telle que la passerelle la donne.
 *
 * Les deux applications l'affichent en permanence : chacun voit sous quelle version il agit.
 */
@Injectable({ providedIn: 'root' })
export class ConfigService {
  private readonly gateway = inject(GatewayReader);

  /** La version courante, ou `null` tant qu'elle n'a pas pu être lue. */
  readonly head = signal<ConfigSnapshot | null>(null);
  /** Code du dernier échec de lecture, s'il y en a eu un. */
  readonly error = signal<string | null>(null);

  /** Relit la version courante auprès de la passerelle. */
  async refresh(): Promise<ConfigSnapshot | null> {
    try {
      const head = await this.gateway.head();
      // Une relecture qui ne change rien ne dérange pas les pages qui dépendent de la version.
      if (head.hash !== this.head()?.hash) {
        this.head.set(head);
      }
      this.error.set(null);
    } catch (failure) {
      this.head.set(null);
      this.error.set(failure instanceof Error ? failure.message : String(failure));
    }
    return this.head();
  }
}
