import { Routes } from '@angular/router';
import { requireKey, requireSession } from 'shared';
import { FirstConnectionPage } from './pages/first-connection';
import { HistoryPage } from './pages/history';
import { LoginPage } from './pages/login';
import { MyKeyPage } from './pages/my-key';
import { NewTransactionPage } from './pages/new-transaction';
import { TasksPage } from './pages/tasks';
import { TransactionPage } from './pages/transaction';

/** Pages du wallet. Sans clé : première connexion ; sans session : connexion. */
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'taches' },
  {
    path: 'premiere-connexion',
    component: FirstConnectionPage,
    title: 'Première connexion — Wallet',
  },
  {
    path: 'connexion',
    component: LoginPage,
    canActivate: [requireKey],
    title: 'Connexion — Wallet',
  },
  {
    path: 'taches',
    component: TasksPage,
    canActivate: [requireSession],
    title: 'Mes tâches — Wallet',
  },
  {
    path: 'nouvelle',
    component: NewTransactionPage,
    canActivate: [requireSession],
    title: 'Nouvelle transaction — Wallet',
  },
  {
    path: 'transactions/:hash',
    component: TransactionPage,
    canActivate: [requireSession],
    title: 'Transaction — Wallet',
  },
  {
    path: 'historique',
    component: HistoryPage,
    canActivate: [requireSession],
    title: 'Historique — Wallet',
  },
  { path: 'ma-cle', component: MyKeyPage, canActivate: [requireKey], title: 'Ma clé — Wallet' },
  { path: '**', redirectTo: 'taches' },
];
