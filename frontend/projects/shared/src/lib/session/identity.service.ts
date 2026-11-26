import { Injectable, inject, signal } from '@angular/core';
import { ApiClient, ApiError, SessionStore } from '../api/api-client';
import { APP_CONFIG } from '../api/app-config';
import { encodeBase64Url } from '../crypto/base64url';
import { Bytes, sha256Hex } from '../crypto/bytes';
import { signEnvelope } from '../crypto/envelope';
import { CreatedKeyFile, createKeyFile, openKeyFile } from '../crypto/key-file';
import { clearIdentity, keyFileBytes, loadIdentity, storeIdentity } from '../crypto/key-vault';
import { KeyEntry, kidOf } from '../crypto/keys';
import { Signer } from '../crypto/signer';
import {
  LoginContent,
  SignedContent,
  encodeContent,
  newObjectId,
  nowSeconds,
} from '../protocol/objects';

/** L'identité rangée dans ce navigateur : qui, et quelle clé publique. */
export interface LocalIdentity {
  personId: string;
  key: KeyEntry;
  /** Identifiant de la clé : c'est lui qu'on compare, de vive voix, avec un administrateur. */
  kid: string;
  /** Texte du fichier de clé chiffré. */
  file: string;
}

/** Un objet signé prêt à être envoyé. */
export interface SignedResult<T extends SignedContent = SignedContent> {
  content: T;
  /** Enveloppe, en base64url de ses octets. */
  envelope: string;
  /** Empreinte du contenu. */
  hash: string;
}

/**
 * La personne devant l'écran : sa clé rangée dans le navigateur, et sa session.
 *
 * La clé n'est jamais gardée déverrouillée : chaque signature redemande le mot de passe, ouvre le
 * fichier de clé, signe, puis oublie la clé.
 */
@Injectable({ providedIn: 'root' })
export class IdentityService {
  private readonly api = inject(ApiClient);
  private readonly store = inject(SessionStore);
  private readonly config = inject(APP_CONFIG);

  /** L'identité rangée dans ce navigateur, ou `null` ; `undefined` tant qu'elle n'a pas été lue. */
  readonly identity = signal<LocalIdentity | null | undefined>(undefined);
  /** La session en cours, ou `null`. */
  readonly session = this.store.session;
  /** Résolue quand l'identité a été lue une première fois. */
  readonly ready: Promise<void> = this.refresh();

  /** Relit l'identité rangée dans le navigateur. */
  async refresh(): Promise<void> {
    const stored = await loadIdentity();
    if (!stored) {
      this.identity.set(null);
      this.store.set(null);
      return;
    }
    const pub = (JSON.parse(stored.file) as { pub: string }).pub;
    this.identity.set({
      personId: stored.personId,
      key: { alg: 'ES256', pub },
      kid: await kidOf(pub),
      file: stored.file,
    });
    if (this.session() && this.session()!.signer !== stored.personId) {
      // La session est celle d'une autre identité que celle de ce navigateur.
      this.store.set(null);
    }
  }

  /** Crée une clé et son fichier chiffré. Rien n'est rangé tant que {@link adopt} n'est pas appelée. */
  createKey(password: string): Promise<CreatedKeyFile> {
    return createKeyFile(password);
  }

  /**
   * Range une identité dans ce navigateur, après avoir vérifié que le mot de passe ouvre le fichier.
   *
   * @throws ProtocolError `KEYFILE_*` si le fichier ne s'ouvre pas
   */
  async adopt(personId: string, file: Bytes, password: string): Promise<void> {
    await openKeyFile(file, password);
    await storeIdentity({ personId, file: new TextDecoder().decode(file) });
    this.store.set(null);
    await this.refresh();
  }

  /** Retire l'identité de ce navigateur. */
  async forget(): Promise<void> {
    await clearIdentity();
    await this.refresh();
  }

  private async signer(password: string): Promise<Signer> {
    const identity = this.identity();
    if (!identity) {
      throw new ApiError(0, 'NO_LOCAL_KEY');
    }
    return openKeyFile(
      keyFileBytes({ personId: identity.personId, file: identity.file }),
      password,
    );
  }

  /**
   * Signe un contenu avec la clé de la personne.
   *
   * @param payload octets exacts du contenu, tels qu'ils ont été montrés à l'écran
   * @throws ProtocolError `KEYFILE_DECRYPT` si le mot de passe est faux
   */
  async sign<T extends SignedContent>(
    content: T,
    payload: Bytes,
    password: string,
  ): Promise<SignedResult<T>> {
    const envelope = await signEnvelope(payload, [await this.signer(password)]);
    return { content, envelope: encodeBase64Url(envelope), hash: await sha256Hex(payload) };
  }

  /** Ouvre une session : signe le défi du serveur avec la clé de la personne. */
  async login(password: string): Promise<void> {
    const identity = this.identity();
    if (!identity) {
      throw new ApiError(0, 'NO_LOCAL_KEY');
    }
    const challenge = await this.api.challenge();
    if (challenge.aud !== this.config.apiUrl) {
      // Le serveur demande une réponse destinée à une autre adresse que la sienne : on ne signe pas.
      throw new ApiError(0, 'API_LOGIN_AUDIENCE');
    }
    const now = nowSeconds();
    const content: LoginContent = {
      typ: 'custody.login',
      v: 1,
      id: newObjectId(),
      signer: identity.personId,
      iat: now,
      aud: challenge.aud,
      challenge: challenge.challenge,
      exp: now + 60,
    };
    const signed = await this.sign(content, encodeContent(content), password);
    this.store.set(await this.api.login(signed.envelope));
  }

  async logout(): Promise<void> {
    try {
      await this.api.logout();
    } catch {
      // la session était déjà fermée
    }
    this.store.set(null);
  }
}
