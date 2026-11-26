import { inject } from '@angular/core';
import { CanActivateFn, Router, Routes } from '@angular/router';
import { ApiClient, requireKey, requireSession } from 'shared';
import { BootstrapPage } from './pages/bootstrap';
import { DraftPage } from './pages/draft';
import { FirstConnectionPage } from './pages/first-connection';
import { HomePage } from './pages/home';
import { JournalPage } from './pages/journal';
import { LoginPage } from './pages/login';
import { MyKeyPage } from './pages/my-key';
import { VersionsPage } from './pages/versions';

/** Tant que le système n'est pas initialisé, le concepteur n'offre que l'initialisation. */
const requireInitialized: CanActivateFn = async () => {
  const router = inject(Router);
  try {
    const state = await inject(ApiClient).bootstrapState();
    return state.state === 'INITIALIZED' ? true : router.parseUrl('/initialisation');
  } catch {
    return router.parseUrl('/initialisation');
  }
};

/** Pages du concepteur. */
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'accueil' },
  { path: 'initialisation', component: BootstrapPage, title: 'Initialisation — Concepteur' },
  {
    path: 'premiere-connexion',
    component: FirstConnectionPage,
    title: 'Première connexion — Concepteur',
  },
  {
    path: 'connexion',
    component: LoginPage,
    canActivate: [requireInitialized, requireKey],
    title: 'Connexion — Concepteur',
  },
  {
    path: 'accueil',
    component: HomePage,
    canActivate: [requireInitialized, requireSession],
    title: 'Accueil — Concepteur',
  },
  {
    path: 'brouillons/:id',
    component: DraftPage,
    canActivate: [requireSession],
    title: 'Brouillon — Concepteur',
  },
  {
    path: 'versions',
    component: VersionsPage,
    canActivate: [requireSession],
    title: 'Versions — Concepteur',
  },
  {
    path: 'journal',
    component: JournalPage,
    canActivate: [requireSession],
    title: 'Journal — Concepteur',
  },
  { path: 'ma-cle', component: MyKeyPage, canActivate: [requireKey], title: 'Ma clé — Concepteur' },
  { path: '**', redirectTo: 'accueil' },
];
