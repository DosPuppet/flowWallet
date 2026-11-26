/** Montants et abréviations : conversions exactes entre la saisie en ETH et les wei signés. */
import { ethToWei, shorten, weiToEth } from './amounts';

describe('Montants', () => {
  it('convertit une saisie en ETH en wei, avec une virgule ou un point', () => {
    expect(ethToWei('0,25')).toBe('250000000000000000');
    expect(ethToWei('1.5')).toBe('1500000000000000000');
    expect(ethToWei(' 3 ')).toBe('3000000000000000000');
    expect(ethToWei('0,000000000000000001')).toBe('1');
  });

  it('reste exact au-delà de ce qu’un nombre flottant sait porter', () => {
    expect(ethToWei('123456789012,123456789012345678')).toBe('123456789012123456789012345678');
    expect(weiToEth('123456789012123456789012345678')).toBe('123456789012,123456789012345678');
  });

  it('refuse ce qui n’est pas un montant strictement positif', () => {
    for (const text of [
      '',
      '0',
      '0,0',
      '-1',
      '1e3',
      'zéro',
      '1,',
      ',5',
      '1,0000000000000000001',
      '1 000',
    ]) {
      expect(ethToWei(text)).toBeNull();
    }
  });

  it('écrit des wei en ETH à la française, sans zéros inutiles', () => {
    expect(weiToEth('250000000000000000')).toBe('0,25');
    expect(weiToEth('1000000000000000000')).toBe('1');
    expect(weiToEth('1')).toBe('0,000000000000000001');
    expect(weiToEth('0')).toBe('0');
  });

  it('abrège une empreinte en gardant le début et la fin', () => {
    expect(shorten('0123456789abcdef0123456789abcdef')).toBe('0123456789…abcdef');
    expect(shorten('0123456789abcdef0123456789abcdef', 4, 2)).toBe('0123…ef');
    expect(shorten('court')).toBe('court');
  });
});
