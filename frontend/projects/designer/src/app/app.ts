import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';

/** Cadre de l'application : bandeau et zone des pages. */
@Component({
  imports: [RouterOutlet],
  selector: 'designer-root',
  styleUrl: './app.css',
  templateUrl: './app.html',
})
export class App {
  protected readonly title = 'Concepteur de workflows';
}
