import { Component, inject, signal } from '@angular/core';
import { ConfigSnapshot, GatewayReader, describeError, formatInstant } from 'shared';
import { describeWorkflow } from './draft-model';

/**
 * Versions : la chaîne de configuration, de l'ancre à la version courante, lue auprès de la
 * passerelle.
 */
@Component({
  selector: 'designer-versions',
  template: `
    <h2>Versions de la configuration</h2>
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
    <p>
      Ancre de confiance : <span class="mono" data-testid="anchor">{{ anchor() }}</span>
    </p>
    @for (version of versions(); track version.hash) {
      <section class="panel" [attr.data-testid]="'version-' + version.seq">
        <h3>Version {{ version.seq }}</h3>
        <dl>
          <dt>Empreinte</dt>
          <dd class="mono">{{ version.hash }}</dd>
          <dt>Écrite par</dt>
          <dd>{{ version.config.signer }}, le {{ date(version.config.iat) }}</dd>
          <dt>Approbations</dt>
          <dd>{{ version.approvals.length }}</dd>
          <dt>Administrateurs</dt>
          <dd>{{ ids(version.config.admins) }} — quorum {{ version.config.adminQuorum }}</dd>
          <dt>Utilisateurs</dt>
          <dd>{{ ids(version.config.users) || 'aucun' }}</dd>
          <dt>Groupes</dt>
          <dd>
            @for (group of version.config.groups; track group.id) {
              <div>{{ group.name }} ({{ group.id }}) : {{ group.members.join(', ') }}</div>
            } @empty {
              aucun
            }
          </dd>
          <dt>Comptes</dt>
          <dd>
            @for (account of version.config.accounts; track account.id) {
              <div>
                {{ account.name }} — <span class="mono">{{ account.address }}</span> ({{
                  account.network
                }}{{ account.active ? '' : ', inactif' }})
              </div>
            } @empty {
              aucun
            }
          </dd>
          <dt>Workflows</dt>
          <dd>
            @for (workflow of version.config.workflows; track workflow.id) {
              <div>{{ workflow.name }} ({{ workflow.account }}) : {{ describe(workflow) }}</div>
            } @empty {
              aucun
            }
          </dd>
        </dl>
      </section>
    }
  `,
})
export class VersionsPage {
  private readonly gateway = inject(GatewayReader);
  protected readonly anchor = signal('');
  protected readonly versions = signal<ConfigSnapshot[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly date = formatInstant;
  protected readonly describe = describeWorkflow;

  constructor() {
    void this.load();
  }

  protected ids(persons: { id: string }[]): string {
    return persons.map((person) => person.id).join(', ');
  }

  private async load(): Promise<void> {
    try {
      const chain = await this.gateway.chain();
      this.anchor.set(chain.anchor);
      this.versions.set([...chain.versions].reverse());
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }
}
