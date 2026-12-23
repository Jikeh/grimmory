import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectQuery} from '@tanstack/angular-query';

import {AppTagComponent} from '../../../shared/ui/tag/app-tag.component';
import type {MoonBookLink} from '../data/moon-sync.models';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {MOON_LINK_COLORS} from '../moon-link-labels';

/** How a book's files stand with Moon+ Reader. Shows nothing while Moon+ sync is off or isn't the user's. */
@Component({
  selector: 'app-moon-book-links',
  imports: [TranslocoDirective, AppTagComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (links().length) {
      <ul class="m-0 flex list-none flex-col gap-1.5 p-0 text-[length:var(--app-text-sm)]" *transloco="let t; prefix: 'moonSync.links'">
        @for (link of links(); track link.bookFileId) {
          <li class="flex flex-wrap items-center gap-x-1.5 gap-y-1">
            <span class="font-semibold text-text">{{ label(link) }}</span>
            <app-tag size="sm" [color]="colors[link.state]" [label]="t('state.' + link.state)" />
            @if (link.moonFileName && link.strategy) {
              <span class="min-w-0 break-words text-text-secondary">
                {{ t('matchedBy', {name: link.moonFileName, strategy: t('strategy.' + link.strategy)}) }}
              </span>
            }
          </li>
        }
      </ul>
    }
  `,
})
export class MoonBookLinksComponent {
  private readonly queries = inject(MoonSyncQueryService);
  readonly bookId = input.required<number>();
  private readonly query = injectQuery(() => this.queries.bookLinks(this.bookId()));

  protected readonly colors = MOON_LINK_COLORS;
  protected readonly links = computed(() => this.query.data() ?? []);

  /** Names the format where a book has more than one. */
  protected label(link: MoonBookLink): string {
    const format = link.fileName.split('.').pop()?.toUpperCase();
    return this.links().length > 1 && format ? `Moon+ (${format}):` : 'Moon+:';
  }
}
