import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { signal } from '@angular/core';
import { APP_CONFIG, IdentityService } from 'shared';
import { App } from './app';

describe('App', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter([]),
        // Le rangement de la clé (IndexedDB) n'existe pas hors d'un navigateur : personne n'est connecté.
        {
          provide: IdentityService,
          useValue: { identity: signal(null), session: signal(null), ready: Promise.resolve() },
        },
        {
          provide: APP_CONFIG,
          useValue: { apiUrl: 'http://localhost:8081', gatewayUrl: 'http://localhost:8082' },
        },
      ],
    }).compileComponents();
  });

  it("affiche le titre de l'application et dit que la configuration n'est pas disponible sans passerelle", async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();

    const page = fixture.nativeElement as HTMLElement;

    expect(page.querySelector('h1')?.textContent).toBe('Concepteur de workflows');
    expect(page.querySelector('footer')?.textContent).toContain('Configuration courante');
  });
});
