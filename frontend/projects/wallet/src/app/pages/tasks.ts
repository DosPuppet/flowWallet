import { Component, OnDestroy, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ApiClient, Task, TransactionSummary, describeError, shorten, weiToEth } from 'shared';

/** Une tâche et la transaction sur laquelle elle porte. */
interface TaskLine {
  task: Task;
  transaction: TransactionSummary | undefined;
}

/** « Mes tâches » : ce que la personne connectée a à valider ou à envoyer. */
@Component({
  selector: 'wallet-tasks',
  imports: [RouterLink],
  template: `
    <h2>Mes tâches</h2>
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
    @if (lines().length === 0) {
      <p class="panel" data-testid="no-task">Aucune tâche en attente.</p>
    } @else {
      <table>
        <thead>
          <tr>
            <th>À faire</th>
            <th>Montant</th>
            <th>Destinataire</th>
            <th>Créée par</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          @for (line of lines(); track line.task.intentHash) {
            <tr>
              <td>
                {{ line.task.kind === 'SEND' ? 'Envoyer' : "Valider l'étape " + line.task.step }}
              </td>
              <td>{{ line.transaction ? eth(line.transaction.amountWei) + ' ETH' : '' }}</td>
              <td class="mono">{{ line.transaction ? short(line.transaction.to) : '' }}</td>
              <td>{{ line.transaction?.creator }}</td>
              <td><a [routerLink]="['/transactions', line.task.intentHash]">Ouvrir</a></td>
            </tr>
          }
        </tbody>
      </table>
    }
  `,
})
export class TasksPage implements OnDestroy {
  private readonly api = inject(ApiClient);
  protected readonly lines = signal<TaskLine[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly eth = weiToEth;
  protected readonly short = shorten;
  private readonly timer = setInterval(() => void this.load(), 2000);

  constructor() {
    void this.load();
  }

  ngOnDestroy(): void {
    clearInterval(this.timer);
  }

  private async load(): Promise<void> {
    try {
      const [tasks, transactions] = await Promise.all([this.api.tasks(), this.api.transactions()]);
      this.lines.set(
        tasks.map((task) => ({
          task,
          transaction: transactions.find((tx) => tx.intentHash === task.intentHash),
        })),
      );
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }
}
