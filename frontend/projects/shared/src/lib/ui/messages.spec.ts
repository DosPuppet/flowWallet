/** Libellés de l'interface : un refus garde toujours son code exact. */
import { ApiError } from '../api/api-client';
import { ProtocolError } from '../crypto/errors';
import { describeError, stateLabel } from './messages';

describe('Libellés', () => {
  it('dit l’étape en cours d’une transaction en attente de validation', () => {
    expect(stateLabel('AWAITING_VALIDATION', 2, 3)).toBe('En attente de validation (étape 2/3)');
    expect(stateLabel('AWAITING_VALIDATION')).toBe('En attente de validation');
    expect(stateLabel('CONFIRMED', 2, 2)).toBe('Confirmée');
  });

  it('accompagne le libellé d’un refus de son code', () => {
    expect(describeError(new ApiError(403, 'TX_CREATOR_NOT_INITIATOR'))).toBe(
      "Vous n'êtes pas initiateur pour ce compte. (TX_CREATOR_NOT_INITIATOR)",
    );
    expect(describeError(new ProtocolError('KEYFILE_DECRYPT', 'x'))).toContain(
      'Mot de passe incorrect',
    );
  });

  it('affiche tel quel un code sans libellé, et le message d’une autre erreur', () => {
    expect(describeError(new ApiError(422, 'CFG_SOMETHING_NEW'))).toBe(
      'Refusé : CFG_SOMETHING_NEW',
    );
    expect(describeError(new Error('Les deux mots de passe ne sont pas identiques.'))).toBe(
      'Les deux mots de passe ne sont pas identiques.',
    );
  });
});
