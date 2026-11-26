import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { IdentityService } from './identity.service';

/** Chemins communs aux deux applications. */
export const FIRST_CONNECTION_PATH = '/premiere-connexion';
export const LOGIN_PATH = '/connexion';

/** Exige une clé rangée dans ce navigateur ; sinon renvoie à la première connexion. */
export const requireKey: CanActivateFn = async () => {
  const identity = inject(IdentityService);
  const router = inject(Router);
  await identity.ready;
  return identity.identity() ? true : router.parseUrl(FIRST_CONNECTION_PATH);
};

/** Exige une session ouverte ; sinon renvoie à la connexion, ou à la première connexion sans clé. */
export const requireSession: CanActivateFn = async () => {
  const identity = inject(IdentityService);
  const router = inject(Router);
  await identity.ready;
  if (!identity.identity()) {
    return router.parseUrl(FIRST_CONNECTION_PATH);
  }
  return identity.session() ? true : router.parseUrl(LOGIN_PATH);
};
