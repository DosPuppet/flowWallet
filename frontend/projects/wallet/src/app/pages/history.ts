import { Component, OnDestroy, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import {
  ApiClient,
  TransactionSummary,
  describeError,
  formatInstant,
  shorten,
  stateLabel,
  weiToEth,
} from 'shared';

/** Historique : toutes les transactions, de la plus récente à la plus ancienne. */
@Component({
  selector: 'wallet-history',
  imports: [RouterLink],
  template: `
    <h2>Historique</h2>
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
    <table>
      <thead>
        <tr>
          <th>Créée le</th>
          <th>Par</th>
          <th>Compte</th>
          <th>Montant</th>
          <th>Destinataire</th>
          <th>État</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        @for (tx of transactions(); track tx.intentHash) {
          <tr>
            <td>{{ date(tx.iat) }}</td>
            <td>{{ tx.creator }}</td>
            <td>{{ tx.account }}</td>
            <td>{{ eth(tx.amountWei) }} ETH</td>
            <td class="mono">{{ short(tx.to) }}</td>
            <td>
              <span class="badge" data-testid="state">{{
                label(tx.state, tx.step, tx.steps)
              }}</span>
            </td>
            <td><a [routerLink]="['/transactions', tx.intentHash]">Détail</a></td>
          </tr>
        } @empty {
          <tr>
            <td colspan="7">Aucune transaction.</td>
          </tr>
        }
      </tbody>
    </table>
  `,
})
export class HistoryPage implements OnDestroy {
  private readonly api = inject(ApiClient);
  protected readonly transactions = signal<TransactionSummary[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly eth = weiToEth;
  protected readonly short = shorten;
  protected readonly date = formatInstant;
  protected readonly label = stateLabel;
  private readonly timer = setInterval(() => void this.load(), 2000);

  constructor() {
    void this.load();
  }

  ngOnDestroy(): void {
    clearInterval(this.timer);
  }

  private async load(): Promise<void> {
    try {
      this.transactions.set(await this.api.transactions());
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }
}
