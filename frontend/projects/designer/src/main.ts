import { bootstrapApplication } from '@angular/platform-browser';
import { APP_CONFIG, loadAppConfig } from 'shared';
import { App } from './app/app';
import { appConfig } from './app/app.config';

// Les adresses des serveurs sont lues dans config.json avant le démarrage de l'application.
loadAppConfig()
  .then((config) =>
    bootstrapApplication(App, {
      ...appConfig,
      providers: [...appConfig.providers, { provide: APP_CONFIG, useValue: config }],
    }),
  )
  .catch((err) => console.error(err));
