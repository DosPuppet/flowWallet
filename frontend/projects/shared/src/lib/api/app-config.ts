import { InjectionToken } from '@angular/core';

/** Adresses des serveurs, lues au lancement de l'application dans `config.json`. */
export interface AppConfig {
  /** Serveur de workflows : c'est aussi le destinataire (`aud`) attendu d'une connexion. */
  apiUrl: string;
  /** Passerelle de signature : les applications y lisent la configuration courante. */
  gatewayUrl: string;
}

export const APP_CONFIG = new InjectionToken<AppConfig>('APP_CONFIG');

const LOCAL: AppConfig = { apiUrl: 'http://localhost:8081', gatewayUrl: 'http://localhost:8082' };

/**
 * Lit `config.json`, servi à côté de l'application. Sans lui, les adresses de la version locale.
 *
 * Les adresses ne sont pas inscrites dans le code : la même construction sert en local, en test
 * et au déploiement.
 */
export async function loadAppConfig(): Promise<AppConfig> {
  try {
    const response = await fetch('config.json', { cache: 'no-store' });
    if (response.ok) {
      const loaded = (await response.json()) as Partial<AppConfig>;
      return {
        apiUrl: loaded.apiUrl ?? LOCAL.apiUrl,
        gatewayUrl: loaded.gatewayUrl ?? LOCAL.gatewayUrl,
      };
    }
  } catch {
    // pas de fichier : adresses locales
  }
  return LOCAL;
}
