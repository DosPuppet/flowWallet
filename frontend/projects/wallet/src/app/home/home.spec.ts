import { TestBed } from '@angular/core/testing';
import { HomePage } from './home';

describe('HomePage', () => {
  it('affiche le contrôle du navigateur de la bibliothèque partagée', async () => {
    await TestBed.configureTestingModule({ imports: [HomePage] }).compileComponents();
    const fixture = TestBed.createComponent(HomePage);
    await fixture.whenStable();

    const page = fixture.nativeElement as HTMLElement;

    expect(page.querySelector('h2')?.textContent).toBe('Socle en place');
    expect(page.querySelector('fw-browser-support')).not.toBeNull();
  });
});
