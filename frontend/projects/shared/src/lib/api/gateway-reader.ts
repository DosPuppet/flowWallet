/**
 * Lecture de la configuration auprès de la passerelle (docs/API.md, section 2.3).
 *
 * Les applications lisent la version courante directement auprès de la passerelle, sans passer
 * par le serveur de workflows : celui-ci ne peut donc pas les maintenir sur une ancienne version.
 * La passerelle est le composant de confiance ; l'application contrôle seulement que le contenu
 * reçu a bien l'empreinte annoncée.
 */
import { Injectable, inject } from '@angular/core';
import { decodeBase64Url } from '../crypto/base64url';
import { parseEnvelope } from '../crypto/envelope';
import { ConfigContent } from '../protocol/objects';
import { ApiError, VersionView } from './api-client';
import { APP_CONFIG } from './app-config';

/** Une version de configuration, lue et décodée. */
export interface ConfigSnapshot {
  seq: number;
  hash: string;
  config: ConfigContent;
  /** Enveloppe telle que la passerelle la garde, en base64url. */
  envelope: string;
  approvals: string[];
}

@Injectable({ providedIn: 'root' })
export class GatewayReader {
  private readonly config = inject(APP_CONFIG);

  private async read<T>(path: string): Promise<T> {
    let response: Response;
    try {
      response = await fetch(this.config.gatewayUrl + path);
    } catch {
      throw new ApiError(0, 'GW_UNREACHABLE');
    }
    const parsed = await response.json();
    if (!response.ok) {
      throw new ApiError(response.status, parsed?.error ?? `HTTP_${response.status}`);
    }
    return parsed as T;
  }

  private static async decode(version: VersionView): Promise<ConfigSnapshot> {
    const envelope = await parseEnvelope(decodeBase64Url(version.envelope));
    if (envelope.contentHash !== version.hash || envelope.typ !== 'custody.config') {
      throw new ApiError(0, 'GW_CONFIG_INCONSISTENT');
    }
    return {
      seq: version.seq,
      hash: version.hash,
      config: envelope.payload as unknown as ConfigContent,
      envelope: version.envelope,
      approvals: version.approvals,
    };
  }

  /** La version que la passerelle tient pour courante. */
  async head(): Promise<ConfigSnapshot> {
    return GatewayReader.decode(await this.read<VersionView>('/gateway/v1/config/head'));
  }

  /** Toute la chaîne, de la version initiale à la courante, et l'ancre. */
  async chain(): Promise<{ anchor: string; versions: ConfigSnapshot[] }> {
    const chain = await this.read<{ anchor: string; versions: VersionView[] }>(
      '/gateway/v1/config-versions',
    );
    return {
      anchor: chain.anchor,
      versions: await Promise.all(chain.versions.map(GatewayReader.decode)),
    };
  }

  /** La version qui a cette empreinte, si elle est dans la chaîne. */
  async version(hash: string): Promise<ConfigSnapshot | null> {
    return (await this.chain()).versions.find((version) => version.hash === hash) ?? null;
  }
}
