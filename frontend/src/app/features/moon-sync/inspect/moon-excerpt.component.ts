import {ChangeDetectionStrategy, Component, input} from '@angular/core';
import {TranslocoPipe} from '@jsverse/transloco';

import type {MoonExcerpt} from '../data/moon-sync.models';

/** The text around a place in a book, with a mark at the place. */
@Component({
  selector: 'app-moon-excerpt',
  imports: [TranslocoPipe],
  host: {class: 'block break-words'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <span class="text-text-secondary">{{ text().before }}</span><span class="mx-0.5 font-bold text-primary" aria-hidden="true">▸</span
    ><span class="sr-only">{{ 'moonSync.inspect.here' | transloco }}</span><span class="text-text">{{ text().after }}</span>
  `,
})
export class MoonExcerptComponent {
  readonly text = input.required<MoonExcerpt>();
}
