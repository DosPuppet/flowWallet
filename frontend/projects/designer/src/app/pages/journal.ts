import { Component, inject, signal } from '@angular/core';
import { ApiClient, AuditEntry, describeError, formatTimestamp, shorten } from 'shared';

/** Journal du serveur de workflows : qui a tenté quoi, et avec quelle issue. */
@Component({
  selector: 'designer-journal',
  template: `
    <h2>Journal</h2>
    <p class="muted">
      Ce journal aide à suivre. Il ne fait pas autorité : ce qui fait autorité, ce sont les objets
      signés.
    </p>
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
    <table>
      <thead>
        <tr>
          <th>N°</th>
          <th>Instant</th>
          <th>Qui</th>
          <th>Opération</th>
          <th>Issue</th>
          <th>Sur</th>
        </tr>
      </thead>
      <tbody>
        @for (entry of entries(); track entry.id) {
          <tr>
            <td>{{ entry.id }}</td>
            <td>{{ date(entry.at) }}</td>
            <td>{{ entry.actor }}</td>
            <td>{{ entry.event }}</td>
            <td [class.ok]="entry.code === 'OK'" [class.error]="entry.code !== 'OK'">
              {{ entry.code }}
            </td>
            <td class="mono">{{ entry.subject ? short(entry.subject) : '' }}</td>
          </tr>
        }
      </tbody>
    </table>
  `,
})
export class JournalPage {
  private readonly api = inject(ApiClient);
  protected readonly entries = signal<AuditEntry[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly short = shorten;
  protected readonly date = formatTimestamp;

  constructor() {
    void this.load();
  }

  private async load(): Promise<void> {
    try {
      this.entries.set((await this.api.audit()).reverse());
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }
}
