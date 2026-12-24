import {DatePipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {RouterLink} from '@angular/router';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectInfiniteQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {MoonHistoryEntryComponent} from './moon-history-entry.component';

/** What Moon+ sync did: with one book, or with all of them for admins. */
@Component({
  selector: 'app-moon-history',
  imports: [DatePipe, RouterLink, TranslocoDirective, AppButtonComponent, AppMessageComponent, MoonHistoryEntryComponent],
  host: {class: 'block'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @if (query.isPending()) {
        <p class="m-0 text-sm text-text-secondary" role="status">{{ t('history.loading') }}</p>
      } @else if (query.isError() && !entries().length) {
        <div class="flex flex-wrap items-center gap-3">
          <app-message color="red">{{ t('history.loadError') }}</app-message>
          <app-button size="sm" [label]="t('retry')" (clicked)="query.refetch()" />
        </div>
      } @else if (entries().length) {
        <ul class="m-0 flex max-h-96 list-none flex-col divide-y divide-border overflow-y-auto p-0 text-sm" tabindex="0" [attr.aria-label]="t('history.title')">
          @for (entry of entries(); track entry.id) {
            <li class="flex flex-col gap-1 py-2">
              <div class="flex flex-wrap items-baseline gap-x-2">
                @if (bookId() === null) {
                  <a class="font-medium text-text-strong underline-offset-2 hover:underline" [routerLink]="['/book', entry.bookId]">{{ entry.bookTitle || entry.fileName }}</a>
                }
                <time class="text-text-secondary" [attr.datetime]="entry.createdAt">{{ entry.createdAt | date: 'medium' }}</time>
                @if (entry.bookTitle || bookId() !== null) {
                  <span class="min-w-0 break-words text-text-secondary">{{ entry.fileName }}</span>
                }
              </div>
              <app-moon-history-entry [entry]="entry" />
            </li>
          }
        </ul>
        @if (query.hasNextPage()) {
          <app-button class="mt-2" size="sm" [label]="t('history.more')" [loading]="query.isFetchingNextPage()" (clicked)="query.fetchNextPage()" />
        }
      } @else {
        <p class="m-0 text-sm text-text-secondary">{{ t('history.empty') }}</p>
      }
    </ng-container>
  `,
})
export class MoonHistoryComponent {
  private readonly queries = inject(MoonSyncQueryService);
  /** Null for every book. */
  readonly bookId = input.required<number | null>();
  protected readonly query = injectInfiniteQuery(() => this.queries.history(this.bookId()));
  protected readonly entries = computed(() => this.query.data()?.pages.flatMap(page => page.entries) ?? []);
}
