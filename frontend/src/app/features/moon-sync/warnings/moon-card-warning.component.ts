import {ChangeDetectionStrategy, Component, inject, input} from '@angular/core';
import {TranslocoPipe} from '@jsverse/transloco';
import {LucideTriangleExclamationPoint} from '@lucide/angular';
import {injectQuery} from '@tanstack/angular-query';

import type {MoonSyncWarnings} from '../data/moon-sync.models';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';

/** An icon on the card of a book, or of a series with a book, whose sync with Moon+ has a warning. The book's page says which. */
@Component({
  selector: 'app-moon-card-warning',
  imports: [TranslocoPipe, LucideTriangleExclamationPoint],
  host: {class: 'contents'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (query.data()) {
      <span
        class="pointer-events-none absolute bottom-2 right-2 z-10 flex size-6 items-center justify-center rounded-md bg-black/70 text-amber-400"
        role="img"
        [attr.aria-label]="'moonSync.warnings.card' | transloco">
        <svg lucideTriangleExclamationPoint class="size-3.5" aria-hidden="true"></svg>
      </span>
    }
  `,
})
export class MoonCardWarningComponent {
  private readonly queries = inject(MoonSyncQueryService);
  readonly bookIds = input.required<readonly number[]>();
  /** Every card asks this, so only the answer for its own books is kept. */
  protected readonly query = injectQuery(() => {
    const bookIds = this.bookIds();
    return {
      ...this.queries.warnings(),
      select: ({books}: MoonSyncWarnings) => books.some(({bookId}) => bookId !== null && bookIds.includes(bookId)),
    };
  });
}
