/**
 * Client du serveur de workflows (docs/API.md, section 3).
 *
 * Les enveloppes signées voyagent en base64url de leurs octets exacts. Tout refus devient une
 * {@link ApiError} qui porte le code rendu par le serveur.
 */
import { Injectable, inject, signal } from '@angular/core';
import { KeyEntry } from '../crypto/keys';
import { readEnrolment } from '../protocol/verify';
import { APP_CONFIG } from './app-config';

/** Refus d'une requête : statut HTTP et code (`API_*`, `TX_*`, `CFG_*`, `GW_*`…). */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
    this.name = 'ApiError';
  }
}

export interface BootstrapState {
  state: 'EMPTY' | 'PROPOSED' | 'INITIALIZED';
  anchor: string | null;
  gatewayError: string | null;
}

export interface SessionInfo {
  token: string;
  signer: string;
  role: 'ADMIN' | 'USER';
  expiresAt: number;
}

export interface Challenge {
  challenge: string;
  aud: string;
  expiresAt: number;
}

export interface EnrolmentView {
  id: number;
  personId: string;
  keys: KeyEntry[];
  keyIds: string[];
  receivedAt: string;
  envelope: string;
}

export interface VersionView {
  seq: number;
  hash: string;
  envelope: string;
  approvals: string[];
}

export interface DraftView {
  id: number;
  status: 'EDITING' | 'FROZEN' | 'PUBLISHED' | 'OBSOLETE';
  author: string;
  content: unknown;
  envelope: string | null;
  hash: string | null;
  seq: number | null;
  quorum: number;
  approvals: { signer: string; envelope: string }[];
  error: string | null;
}

export interface CreatedKey {
  keyRef: string;
  publicKey: string;
  address: string;
}

export type TransactionState =
  | 'AWAITING_VALIDATION'
  | 'READY_TO_SEND'
  | 'SENDING'
  | 'SENT'
  | 'CONFIRMED'
  | 'FAILED'
  | 'REJECTED'
  | 'CANCELLED'
  | 'EXPIRED';

export interface TransactionSummary {
  intentHash: string;
  state: TransactionState;
  step: number;
  steps: number;
  creator: string;
  account: string;
  network: string;
  to: string;
  amountWei: string;
  iat: number;
  exp: number;
  failureCode: string | null;
  txHash: string | null;
}

export interface TransactionDetail {
  summary: TransactionSummary;
  intent: string;
  validations: string[];
  cancellation: string | null;
  sendOrder: string | null;
}

export interface Task {
  kind: 'VALIDATE' | 'SEND' | 'APPROVE';
  intentHash: string | null;
  step: number | null;
  draftId: number | null;
}

export interface AuditEntry {
  id: number;
  at: string;
  actor: string | null;
  event: string;
  code: string;
  subject: string | null;
  detail: string | null;
}

/** Jeton de la session en cours : gardé en mémoire et, le temps de l'onglet, dans `sessionStorage`. */
@Injectable({ providedIn: 'root' })
export class SessionStore {
  private static readonly KEY = 'flowwallet.session';
  readonly session = signal<SessionInfo | null>(SessionStore.restore());

  private static restore(): SessionInfo | null {
    try {
      const stored = sessionStorage.getItem(SessionStore.KEY);
      return stored ? (JSON.parse(stored) as SessionInfo) : null;
    } catch {
      return null;
    }
  }

  set(session: SessionInfo | null): void {
    this.session.set(session);
    if (session) {
      sessionStorage.setItem(SessionStore.KEY, JSON.stringify(session));
    } else {
      sessionStorage.removeItem(SessionStore.KEY);
    }
  }
}

@Injectable({ providedIn: 'root' })
export class ApiClient {
  private readonly config = inject(APP_CONFIG);
  private readonly store = inject(SessionStore);

  /** Appel du serveur. `authorization` remplace l'en-tête de session (code d'initialisation). */
  private async call<T>(
    method: string,
    path: string,
    body?: unknown,
    authorization?: string,
  ): Promise<T> {
    const headers: Record<string, string> = {};
    const token = this.store.session()?.token;
    if (authorization ?? token) {
      headers['Authorization'] = authorization ?? `Bearer ${token}`;
    }
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    let response: Response;
    try {
      response = await fetch(this.config.apiUrl + path, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw new ApiError(0, 'API_UNREACHABLE');
    }
    const text = await response.text();
    const parsed = text ? JSON.parse(text) : null;
    if (!response.ok) {
      if (response.status === 401 && !authorization) {
        // La session n'est plus valable : on l'oublie, l'application renverra à la connexion.
        this.store.set(null);
      }
      throw new ApiError(response.status, parsed?.error ?? `HTTP_${response.status}`);
    }
    return parsed as T;
  }

  private static bootstrap(code: string): string {
    return `Bootstrap ${code}`;
  }

  // --- Initialisation et enrôlement -----------------------------------------------------------

  bootstrapState(): Promise<BootstrapState> {
    return this.call('GET', '/api/bootstrap');
  }

  bootstrap(config: string, code: string): Promise<BootstrapState> {
    return this.call('POST', '/api/bootstrap', { config }, ApiClient.bootstrap(code));
  }

  enrol(enrolment: string): Promise<{ personId: string }> {
    return this.call('POST', '/api/enrolments', { enrolment });
  }

  /**
   * Demandes d'enrôlement, vérifiées ici ; avec le code d'initialisation tant que rien n'existe.
   */
  async enrolments(bootstrapCode?: string): Promise<EnrolmentView[]> {
    const received = await this.call<EnrolmentView[]>(
      'GET',
      '/api/enrolments',
      undefined,
      bootstrapCode ? ApiClient.bootstrap(bootstrapCode) : undefined,
    );
    // Le serveur n'est pas cru sur parole : la personne, ses clés et leurs identifiants sont
    // relus dans la demande signée. Une demande qui ne se vérifie pas n'est pas proposée.
    const checked: EnrolmentView[] = [];
    for (const view of received) {
      try {
        checked.push({ ...view, ...(await readEnrolment(view.envelope)) });
      } catch {
        // demande illisible ou mal signée : ignorée
      }
    }
    return checked;
  }

  invite(personId: string): Promise<{ personId: string; code: string }> {
    return this.call('POST', '/api/invitations', { personId });
  }

  // --- Connexion -----------------------------------------------------------------------------

  challenge(): Promise<Challenge> {
    return this.call('POST', '/api/auth/challenge');
  }

  login(login: string): Promise<SessionInfo> {
    return this.call('POST', '/api/auth/login', { login });
  }

  logout(): Promise<unknown> {
    return this.call('POST', '/api/auth/logout');
  }

  me(): Promise<{ signer: string; role: 'ADMIN' | 'USER' }> {
    return this.call('GET', '/api/auth/me');
  }

  // --- Configuration -------------------------------------------------------------------------

  createKey(): Promise<CreatedKey> {
    return this.call('POST', '/api/config/keys');
  }

  drafts(): Promise<DraftView[]> {
    return this.call('GET', '/api/config/drafts');
  }

  draft(id: number): Promise<DraftView> {
    return this.call('GET', `/api/config/drafts/${id}`);
  }

  createDraft(content: unknown): Promise<DraftView> {
    return this.call('POST', '/api/config/drafts', { content });
  }

  updateDraft(id: number, content: unknown): Promise<DraftView> {
    return this.call('PUT', `/api/config/drafts/${id}`, { content });
  }

  freeze(id: number, config: string): Promise<DraftView> {
    return this.call('POST', `/api/config/drafts/${id}/freeze`, { config });
  }

  approve(id: number, approval: string): Promise<DraftView> {
    return this.call('POST', `/api/config/drafts/${id}/approvals`, { approval });
  }

  publish(id: number): Promise<DraftView> {
    return this.call('POST', `/api/config/drafts/${id}/publication`);
  }

  // --- Transactions --------------------------------------------------------------------------

  tasks(): Promise<Task[]> {
    return this.call('GET', '/api/tasks');
  }

  transactions(): Promise<TransactionSummary[]> {
    return this.call('GET', '/api/transactions');
  }

  transaction(intentHash: string): Promise<TransactionDetail> {
    return this.call('GET', `/api/transactions/${intentHash}`);
  }

  createTransaction(intent: string): Promise<TransactionSummary> {
    return this.call('POST', '/api/transactions', { intent });
  }

  validate(intentHash: string, validation: string): Promise<TransactionSummary> {
    return this.call('POST', `/api/transactions/${intentHash}/validations`, { validation });
  }

  cancel(intentHash: string, cancellation: string): Promise<TransactionSummary> {
    return this.call('POST', `/api/transactions/${intentHash}/cancellation`, { cancellation });
  }

  send(intentHash: string, sendOrder: string): Promise<TransactionSummary> {
    return this.call('POST', `/api/transactions/${intentHash}/send-order`, { sendOrder });
  }

  balance(address: string, network: string): Promise<{ balanceWei: string }> {
    return this.call(
      'GET',
      `/api/accounts/${address}/balance?network=${encodeURIComponent(network)}`,
    );
  }

  audit(): Promise<AuditEntry[]> {
    return this.call('GET', '/api/audit');
  }
}
