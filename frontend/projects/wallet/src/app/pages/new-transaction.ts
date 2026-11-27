import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  Account,
  ApiClient,
  ConfigService,
  ConfigSnapshot,
  IdentityService,
  IntentContent,
  SignPanel,
  SignedResult,
  describeError,
  ethToWei,
  formatInstant,
  newObjectId,
  nowSeconds,
  weiToEth,
} from 'shared';

/**
 * Nouvelle transaction : la personne compose un transfert, relit ce qu'elle va signer, signe.
 *
 * L'intention ne dit ni le nonce ni les frais : c'est la passerelle qui construit la transaction
 * à partir d'elle, sous les plafonds de la configuration.
 */
@Component({
  selector: 'wallet-new-transaction',
  imports: [FormsModule, SignPanel],
  template: `
    <h2>Nouvelle transaction</h2>
    @if (accounts().length === 0) {
      <p class="panel" data-testid="no-account">
        Vous n'êtes initiateur d'aucun compte dans la configuration courante.
      </p>
    } @else if (!intent()) {
      <form class="panel" (ngSubmit)="prepare()">
        <label>
          Compte
          <select name="account" [(ngModel)]="accountId" (ngModelChange)="readBalance()" required>
            @for (account of accounts(); track account.id) {
              <option [value]="account.id">{{ account.name }} ({{ account.network }})</option>
            }
          </select>
        </label>
        @if (balance(); as wei) {
          <p class="muted">
            Solde du compte : <span data-testid="balance">{{ eth(wei) }} ETH</span> (les frais du
            réseau s'ajoutent au montant)
          </p>
        }
        <label
          >Destinataire (adresse) <input name="to" [(ngModel)]="to" required placeholder="0x…"
        /></label>
        <label
          >Montant en ETH
          <input name="amount" [(ngModel)]="amount" required inputmode="decimal" placeholder="0,25"
        /></label>
        <label>
          Validité
          <select name="lifetime" [(ngModel)]="lifetime">
            <option [ngValue]="60">1 minute</option>
            <option [ngValue]="3600">1 heure</option>
            <option [ngValue]="14400">4 heures</option>
            <option [ngValue]="86400">24 heures</option>
          </select>
        </label>
        <button type="submit">Relire avant de signer</button>
      </form>
    } @else {
      <fw-sign-panel
        [content]="intent()!"
        [summary]="summary()"
        label="Signer et créer la transaction"
        (signed)="submit($event)"
        (cancelled)="intent.set(null)"
      />
    }
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
  `,
})
export class NewTransactionPage {
  private readonly api = inject(ApiClient);
  private readonly config = inject(ConfigService);
  private readonly identity = inject(IdentityService);
  private readonly router = inject(Router);

  private readonly head = signal<ConfigSnapshot | null>(null);
  protected readonly intent = signal<IntentContent | null>(null);
  protected readonly error = signal<string | null>(null);
  /** Solde du compte choisi, en wei : une indication donnée par le serveur, rien n'en dépend. */
  protected readonly balance = signal<string | null>(null);
  protected readonly eth = weiToEth;

  protected accountId = '';
  protected to = '';
  protected amount = '';
  protected lifetime = 3600;

  /** Comptes actifs dont la personne connectée peut créer une transaction. */
  protected readonly accounts = computed<Account[]>(() => {
    const config = this.head()?.config;
    const me = this.identity.session()?.signer;
    if (!config || !me) {
      return [];
    }
    return config.accounts.filter((account) => {
      const workflow = config.workflows.find(
        (w) => w.account === account.id && w.intentKind === 'eth.transfer',
      );
      const initiators = config.groups.find((group) => group.id === workflow?.initiatorGroup);
      return account.active && initiators?.members.includes(me);
    });
  });

  protected readonly summary = computed<[string, string][]>(() => {
    const intent = this.intent();
    const account = this.head()?.config.accounts.find(
      (candidate) => candidate.id === intent?.account,
    );
    if (!intent || !account) {
      return [];
    }
    return [
      ['Compte', `${account.name} — ${account.address}`],
      ['Réseau', intent.params.network],
      ['Destinataire', intent.params.to],
      ['Montant', `${weiToEth(intent.params.amountWei)} ETH (${intent.params.amountWei} wei)`],
      ['Expire le', formatInstant(intent.exp)],
      ['Configuration', `version ${this.head()!.seq}`],
    ];
  });

  constructor() {
    void this.load();
  }

  private async load(): Promise<void> {
    this.head.set(await this.config.refresh());
    this.accountId = this.accounts()[0]?.id ?? '';
    await this.readBalance();
  }

  protected async readBalance(): Promise<void> {
    const account = this.accounts().find((candidate) => candidate.id === this.accountId);
    this.balance.set(null);
    if (!account) {
      return;
    }
    try {
      this.balance.set((await this.api.balance(account.address, account.network)).balanceWei);
    } catch {
      // Sans solde lisible, le formulaire reste utilisable : la passerelle jugera.
    }
  }

  protected prepare(): void {
    this.error.set(null);
    const head = this.head();
    const account = this.accounts().find((candidate) => candidate.id === this.accountId);
    const to = this.to.trim().toLowerCase();
    const amountWei = ethToWei(this.amount);
    if (!head || !account) {
      this.error.set('Choisissez un compte.');
      return;
    }
    if (!/^0x[0-9a-f]{40}$/.test(to)) {
      this.error.set("L'adresse du destinataire doit faire 0x suivi de 40 chiffres hexadécimaux.");
      return;
    }
    if (!amountWei) {
      this.error.set('Le montant doit être un nombre strictement positif, par exemple 0,25.');
      return;
    }
    const now = nowSeconds();
    this.intent.set({
      typ: 'custody.intent',
      v: 1,
      id: newObjectId(),
      signer: this.identity.session()!.signer,
      iat: now,
      config: head.hash,
      account: account.id,
      kind: 'eth.transfer',
      params: { network: account.network, to, amountWei },
      exp: now + Math.min(this.lifetime, head.config.maxIntentLifetime),
    });
  }

  protected async submit(signed: SignedResult): Promise<void> {
    try {
      await this.api.createTransaction(signed.envelope);
      await this.router.navigate(['/transactions', signed.hash]);
    } catch (failure) {
      this.error.set(describeError(failure));
      this.intent.set(null);
    }
  }
}
