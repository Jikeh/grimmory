import {ChangeDetectionStrategy, Component, effect, inject} from '@angular/core';
import {RouterLink} from '@angular/router';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectQuery, QueryClient} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../../../shared/ui/message/app-message.component';
import {AppTagComponent} from '../../../../../shared/ui/tag/app-tag.component';
import {moonSyncQueryKeys} from '../../../../moon-sync/data/moon-sync-query-keys';
import {MoonSyncQueryService} from '../../../../moon-sync/data/moon-sync-query.service';
import {MOON_LINK_COLORS} from '../../../../moon-sync/moon-link-colors';

/** Which books are linked to Moon+, and which of Moon+'s aren't. */
@Component({
  selector: 'app-moon-links',
  imports: [RouterLink, TranslocoDirective, AppButtonComponent, AppMessageComponent, AppTagComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @if (overview.isPending()) {
        <p class="m-0 text-sm text-text-secondary" role="status">{{ t('links.loading') }}</p>
      } @else if (overview.isError()) {
        <div class="flex flex-wrap items-center gap-3">
          <app-message color="red">{{ t('links.loadError') }}</app-message>
          <app-button size="sm" [label]="t('retry')" (clicked)="overview.refetch()" />
        </div>
      } @else if (overview.data()?.linking) {
        <p class="m-0 text-sm text-text-secondary" role="status">{{ t('links.linking') }}</p>
      } @else if (overview.data(); as data) {
        <div class="flex flex-col gap-4">
          @if (data.problem; as problem) {
            <app-message color="red">{{ t('problem.' + problem) }}</app-message>
          }
          @if (data.spareFiles === 0) {
            <app-message color="amber">{{ t('links.noSpareFiles') }}</app-message>
          } @else if (data.spareFiles !== null) {
            <p class="m-0 text-sm text-text-secondary">{{ t('links.spareFiles', {count: data.spareFiles}) }}</p>
          }

          <section class="flex flex-col gap-2">
            <h4 class="m-0 text-sm font-semibold text-text-strong">{{ t('links.linked', {count: data.linked.length}) }}</h4>
            <ul class="m-0 flex max-h-96 list-none flex-col divide-y divide-border overflow-y-auto p-0 text-sm" tabindex="0" [attr.aria-label]="t('links.linked', {count: data.linked.length})">
              @for (link of data.linked; track link.bookFileId) {
                <li class="flex flex-col gap-1 py-2">
                  <div class="flex flex-wrap items-center gap-2">
                    <a class="font-medium text-text-strong underline-offset-2 hover:underline" [routerLink]="['/book', link.bookId]">{{ link.bookTitle }}</a>
                    <app-tag size="sm" [color]="colors[link.state]" [label]="t('links.state.' + link.state)" />
                    <a class="ml-auto text-text-secondary underline underline-offset-2 hover:text-text" [routerLink]="['/book', link.bookId, 'moon-sync']" [attr.aria-label]="t('inspect.linkFor', {book: link.bookTitle})">{{ t('inspect.link') }}</a>
                  </div>
                  <span class="break-words text-text-secondary">{{ link.moonFileName }}</span>
                </li>
              }
            </ul>
          </section>

          @if (data.unlinked.length) {
            <section class="flex flex-col gap-2">
              <h4 class="m-0 text-sm font-semibold text-text-strong">{{ t('links.unlinked', {count: data.unlinked.length}) }}</h4>
              <ul class="m-0 flex max-h-96 list-none flex-col divide-y divide-border overflow-y-auto p-0 text-sm" tabindex="0" [attr.aria-label]="t('links.unlinked', {count: data.unlinked.length})">
                @for (book of data.unlinked; track book.moonFileName) {
                  <li class="flex flex-col gap-1 py-2">
                    <span class="break-words font-medium text-text-strong">{{ book.moonFileName }}</span>
                    <span class="text-text-secondary">{{ t('links.reason.' + (book.reason ?? 'NOT_CHECKED')) }}</span>
                  </li>
                }
              </ul>
            </section>
          }
        </div>
      }
    </ng-container>
  `,
})
export class MoonLinksComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly queryClient = inject(QueryClient);
  protected readonly overview = injectQuery(() => this.queries.overview());
  protected readonly colors = MOON_LINK_COLORS;

  constructor() {
    let wasLinking = false;
    effect(() => {
      const linking = this.overview.data()?.linking ?? false;
      if (wasLinking && !linking) {
        // Linking tells the history about books that Moon+ has twice.
        void this.queryClient.invalidateQueries({queryKey: moonSyncQueryKeys.histories()});
      }
      wasLinking = linking;
    });
  }
}
