/**
 * Montants : les objets signés portent des wei en chaîne décimale ; l'écran parle en ETH.
 * Tout se fait en entiers (`BigInt`) : jamais de nombre flottant sur un montant.
 */

const WEI_PER_ETH = 10n ** 18n;

/**
 * Convertit un montant en ETH saisi à l'écran (« 0,25 », « 1.5 ») en wei.
 *
 * @returns les wei en chaîne décimale, ou `null` si la saisie n'est pas un montant strictement positif
 */
export function ethToWei(text: string): string | null {
  const match = /^(\d{1,12})(?:[.,](\d{1,18}))?$/.exec(text.trim());
  if (!match) {
    return null;
  }
  const wei = BigInt(match[1]) * WEI_PER_ETH + BigInt((match[2] ?? '').padEnd(18, '0'));
  return wei > 0n ? wei.toString() : null;
}

/** Écrit des wei en ETH, à la française : « 0,25 ». */
export function weiToEth(wei: string): string {
  const value = BigInt(wei);
  const whole = value / WEI_PER_ETH;
  const fraction = (value % WEI_PER_ETH).toString().padStart(18, '0').replace(/0+$/, '');
  return fraction ? `${whole},${fraction}` : whole.toString();
}

/** Écrit une date du protocole (secondes depuis 1970) en date et heure locales. */
export function formatInstant(seconds: number): string {
  return new Date(seconds * 1000).toLocaleString('fr-FR', {
    dateStyle: 'short',
    timeStyle: 'medium',
  });
}

/** Abrège une empreinte ou une adresse pour l'affichage : début et fin. */
export function shorten(value: string, head = 10, tail = 6): string {
  return value.length <= head + tail + 1 ? value : `${value.slice(0, head)}…${value.slice(-tail)}`;
}

/** Écrit un instant donné par un serveur (ISO 8601) en date et heure locales. */
export function formatTimestamp(iso: string): string {
  const date = new Date(iso);
  return Number.isNaN(date.getTime())
    ? iso
    : date.toLocaleString('fr-FR', { dateStyle: 'short', timeStyle: 'medium' });
}
