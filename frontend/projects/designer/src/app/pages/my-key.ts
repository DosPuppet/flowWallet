import { Component, inject } from '@angular/core';
import { Router } from '@angular/router';
import { MyKey } from 'shared';

@Component({
  selector: 'designer-my-key',
  imports: [MyKey],
  template: `<fw-my-key (removed)="removed()" />`,
})
export class MyKeyPage {
  private readonly router = inject(Router);

  protected removed(): void {
    void this.router.navigateByUrl('/premiere-connexion');
  }
}
