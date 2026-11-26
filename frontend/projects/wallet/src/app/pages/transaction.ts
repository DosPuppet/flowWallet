import { Component, OnDestroy, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import {
  ApiClient,
  CancellationContent,
  CheckedObject,
  ConfigContent,
  GatewayReader,
  IdentityService,
  IntentContent,
  SendOrderContent,
  SignPanel,
  SignedContent,
  SignedResult,
  Task,
  TransactionDetail,
  ValidationContent,
  checkSigned,
  decodeBase64Url,
  describeError,
  formatInstant,
  newObjectId,
  nowSeconds,
  parseEnvelope,
  shorten,
  stateLabel,
  weiToEth,
} from 'shared';

/** Ce que la personne s'apprête à signer sur cette transaction. */
interface Pending {
  kind: 'validation' | 'send' | 'cancellation';
  content: SignedContent;
  summary: [string, string][];
  label: string;
}

/**
 * Détail d'une transaction : où elle en est, qui a signé quoi, et ce que la personne connectée
 * peut y faire — valider, rejeter, envoyer, annuler.
 *
 * Le serveur de workflows n'est pas de confiance : chaque objet qu'il rend est revérifié ici,
 * avec les clés de la version de configuration que cite l'intention, lue auprès de la passerelle.
 * Ce que l'écran dit de la transaction (compte, destinataire, montant) est lu dans l'intention
 * signée, dont l'empreinte doit être celle de l'adresse de la page ; le résumé du serveur ne sert
 * qu'à dire où en est la transaction. Sans intention vérifiée, aucune action n'est proposée.
 */
@Component({
  selector: 'wallet-transaction',
  imports: [FormsModule, SignPanel],
  template: `
    <h2>Transaction</h2>
    @if (error()) {
      <p class="error" role="alert">{{ error() }}</p>
    }
    @if (detail(); as tx) {
      <section class="panel">
        <p>
          <span class="badge" data-testid="state">{{
            label(tx.summary.state, tx.summary.step, tx.summary.steps)
          }}</span>
          @if (tx.summary.failureCode) {
            <span class="error">{{ tx.summary.failureCode }}</span>
          }
        </p>
        <dl>
          @if (intent(); as signed) {
            <dt>Créée par</dt>
            <dd>{{ signed.content.signer }}, le {{ date(signed.content.iat) }}</dd>
            <dt>Compte</dt>
            <dd>{{ signed.content.account }} ({{ signed.content.params.network }})</dd>
            <dt>Destinataire</dt>
            <dd class="mono" data-testid="to">{{ signed.content.params.to }}</dd>
            <dt>Montant</dt>
            <dd data-testid="amount">{{ eth(signed.content.params.amountWei) }} ETH</dd>
            <dt>Expire le</dt>
            <dd>{{ date(signed.content.exp) }}</dd>
          }
          @if (tx.summary.txHash) {
            <dt>Transaction sur le réseau</dt>
            <dd class="mono" data-testid="tx-hash">{{ tx.summary.txHash }}</dd>
          }
        </dl>
      </section>

      <section class="panel">
        <h3>Signatures</h3>
        <table>
          <thead>
            <tr>
              <th>Objet</th>
              <th>Signé par</th>
              <th>Le</th>
              <th>Vérification</th>
            </tr>
          </thead>
          <tbody>
            @for (line of objects(); track line.checked.hash) {
              <tr>
                <td>{{ line.label }}</td>
                <td>{{ line.checked.content.signer }}</td>
                <td>{{ date(line.checked.content.iat) }}</td>
                <td>
                  @if (line.checked.verified) {
                    <span class="ok">✓ signature vérifiée</span>
                  } @else {
                    <span class="error">✗ {{ line.checked.error }}</span>
                  }
                </td>
              </tr>
            }
          </tbody>
        </table>
      </section>

      @if (pending(); as action) {
        <fw-sign-panel
          [content]="action.content"
          [summary]="action.summary"
          [label]="action.label"
          (signed)="submit($event)"
          (cancelled)="pending.set(null)"
        />
      } @else if (!intent()?.verified) {
        <section class="panel">
          <h3>Actions</h3>
          <p class="error" data-testid="untrusted">
            La signature de l'intention ne se vérifie pas : rien ne peut être signé sur cette
            transaction.
          </p>
        </section>
      } @else {
        <section class="panel">
          <h3>Actions</h3>
          @if (task()?.kind === 'VALIDATE') {
            <label
              >Commentaire (facultatif) <input name="comment" [(ngModel)]="comment" maxlength="500"
            /></label>
            <button type="button" (click)="decide('approve')">
              Valider l'étape {{ task()!.step }}
            </button>
            <button type="button" class="danger" (click)="decide('reject')">Rejeter</button>
          }
          @if (task()?.kind === 'SEND') {
            <button type="button" (click)="send()">Envoyer la transaction</button>
          }
          @if (canCancel()) {
            <button type="button" class="secondary" (click)="cancel()">
              Annuler la transaction
            </button>
          }
          @if (!task() && !canCancel()) {
            <p class="muted" data-testid="no-action">
              Vous n'avez rien à faire sur cette transaction.
            </p>
          }
        </section>
      }
    }
  `,
})
export class TransactionPage implements OnDestroy {
  private readonly api = inject(ApiClient);
  private readonly gateway = inject(GatewayReader);
  private readonly identity = inject(IdentityService);
  private readonly intentHash = inject(ActivatedRoute).snapshot.paramMap.get('hash')!;

  protected readonly detail = signal<TransactionDetail | null>(null);
  /** L'intention signée, relue ici : c'est elle qui dit ce qu'est la transaction. */
  protected readonly intent = signal<CheckedObject<IntentContent> | null>(null);
  protected readonly task = signal<Task | null>(null);
  protected readonly pending = signal<Pending | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly objects = signal<{ label: string; checked: CheckedObject<SignedContent> }[]>(
    [],
  );
  private validations: CheckedObject<ValidationContent>[] = [];
  private config: ConfigContent | null = null;

  protected comment = '';
  protected readonly eth = weiToEth;
  protected readonly date = formatInstant;
  protected readonly label = stateLabel;
  private readonly timer = setInterval(() => void this.load(), 2000);

  protected readonly canCancel = computed(() => {
    const tx = this.detail();
    const open =
      tx?.summary.state === 'AWAITING_VALIDATION' || tx?.summary.state === 'READY_TO_SEND';
    return open && this.intent()?.content.signer === this.identity.session()?.signer;
  });

  constructor() {
    void this.load();
  }

  ngOnDestroy(): void {
    clearInterval(this.timer);
  }

  private async load(): Promise<void> {
    if (this.pending()) {
      // Rien ne bouge à l'écran pendant qu'on relit ce qu'on va signer.
      return;
    }
    try {
      const detail = await this.api.transaction(this.intentHash);
      const read = await parseEnvelope(decodeBase64Url(detail.intent));
      if (read.contentHash !== this.intentHash) {
        throw new Error("Le serveur a rendu une autre transaction que celle de l'adresse.");
      }
      // La transaction est jugée selon la version que cite son intention.
      const cited = (read.payload as unknown as IntentContent).config;
      this.config ??= (await this.gateway.version(cited))?.config ?? null;
      if (!this.config) {
        throw new Error(
          'La version de configuration que cite cette transaction est inconnue de la passerelle.',
        );
      }
      const intent = await checkSigned<IntentContent>(detail.intent, this.config, 'custody.intent');
      const lines: { label: string; checked: CheckedObject<SignedContent> }[] = [];
      lines.push({ label: 'Intention', checked: intent });
      this.validations = [];
      for (const envelope of detail.validations) {
        const checked = this.sameIntent(
          await checkSigned<ValidationContent>(envelope, this.config, 'custody.validation'),
        );
        this.validations.push(checked);
        const what = checked.content.decision === 'approve' ? 'Validation' : 'Rejet';
        lines.push({ label: `${what}, étape ${checked.content.step}`, checked });
      }
      if (detail.cancellation) {
        lines.push({
          label: 'Annulation',
          checked: this.sameIntent(
            await checkSigned<CancellationContent>(
              detail.cancellation,
              this.config,
              'custody.cancellation',
            ),
          ),
        });
      }
      if (detail.sendOrder) {
        lines.push({
          label: "Ordre d'envoi",
          checked: this.sameIntent(
            await checkSigned<SendOrderContent>(
              detail.sendOrder,
              this.config,
              'custody.send-order',
            ),
          ),
        });
      }
      const tasks = await this.api.tasks();
      this.intent.set(intent);
      this.objects.set(lines);
      this.task.set(tasks.find((task) => task.intentHash === this.intentHash) ?? null);
      this.detail.set(detail);
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
    }
  }

  /** Un objet qui ne porte pas sur cette transaction n'est pas tenu pour vérifié. */
  private sameIntent<T extends SignedContent & { intent: string }>(
    checked: CheckedObject<T>,
  ): CheckedObject<T> {
    return checked.content.intent === this.intentHash
      ? checked
      : { ...checked, verified: false, error: 'ne porte pas sur cette transaction' };
  }

  /** Empreintes, triées, des validations vérifiées et retenues à une étape. */
  private approvalsOf(step: number): string[] {
    return this.validations
      .filter(
        (validation) =>
          validation.verified &&
          validation.content.step === step &&
          validation.content.decision === 'approve',
      )
      .map((validation) => validation.hash)
      .sort();
  }

  /** Champs communs d'un nouvel objet signé par la personne connectée. */
  private header<T extends string>(
    typ: T,
  ): { typ: T; v: 1; id: string; signer: string; iat: number } {
    return {
      typ,
      v: 1,
      id: newObjectId(),
      signer: this.identity.session()!.signer,
      iat: nowSeconds(),
    };
  }

  private recap(): [string, string][] {
    // Ce qui est rappelé avant de signer vient de l'intention vérifiée, pas du résumé du serveur.
    const intent = this.intent()!.content;
    return [
      ['Transaction', shorten(this.intentHash)],
      ['Compte', `${intent.account} (${intent.params.network})`],
      ['Montant', `${weiToEth(intent.params.amountWei)} ETH`],
      ['Destinataire', intent.params.to],
      ['Créée par', intent.signer],
    ];
  }

  protected decide(decision: 'approve' | 'reject'): void {
    const step = this.task()!.step!;
    const content: ValidationContent = {
      ...this.header('custody.validation'),
      intent: this.intentHash,
      step,
      decision,
      prev: this.approvalsOf(step - 1),
      ...(this.comment.trim() ? { comment: this.comment.trim() } : {}),
    };
    this.pending.set({
      kind: 'validation',
      content,
      summary: [
        [
          'Décision',
          decision === 'approve' ? `Valider l'étape ${step}` : `Rejeter à l'étape ${step}`,
        ],
        ...this.recap(),
      ],
      label: decision === 'approve' ? 'Signer la validation' : 'Signer le rejet',
    });
  }

  protected send(): void {
    const content: SendOrderContent = {
      ...this.header('custody.send-order'),
      intent: this.intentHash,
      validations: this.approvalsOf(this.detail()!.summary.steps),
      exp: nowSeconds() + 600,
    };
    this.pending.set({
      kind: 'send',
      content,
      summary: [['Décision', 'Envoyer la transaction'], ...this.recap()],
      label: "Signer l'ordre d'envoi",
    });
  }

  protected cancel(): void {
    const content: CancellationContent = {
      ...this.header('custody.cancellation'),
      intent: this.intentHash,
    };
    this.pending.set({
      kind: 'cancellation',
      content,
      summary: [['Décision', 'Annuler la transaction'], ...this.recap()],
      label: "Signer l'annulation",
    });
  }

  protected async submit(signed: SignedResult): Promise<void> {
    const kind = this.pending()!.kind;
    this.pending.set(null);
    try {
      if (kind === 'validation') {
        await this.api.validate(this.intentHash, signed.envelope);
      } else if (kind === 'send') {
        await this.api.send(this.intentHash, signed.envelope);
      } else {
        await this.api.cancel(this.intentHash, signed.envelope);
      }
      this.comment = '';
      this.error.set(null);
    } catch (failure) {
      this.error.set(describeError(failure));
      return;
    }
    await this.load();
  }
}
