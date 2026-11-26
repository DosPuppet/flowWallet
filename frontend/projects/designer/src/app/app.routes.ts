import { Routes } from '@angular/router';
import { HomePage } from './home/home';

/** Pages de l'application. Au lot 0 : la page d'accueil seulement. */
export const routes: Routes = [
  { path: '', component: HomePage, title: 'Concepteur de workflows — flowWallet' },
];
