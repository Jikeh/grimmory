import {DatePipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, inject} from '@angular/core';
import {RouterLink} from '@angular/router';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {MoonWarningTextComponent} from './moon-warning-text.component';

/** Everything that is wrong with sync right now, for admins. */
@Component({
  selector: 'app-moon-warning-overview',
  imports: [DatePipe, RouterLink, TranslocoDirective, AppButtonComponent, AppMessageComponent, MoonWarningTextComponent],
  host: {class: 'block'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @if (query.data(); as warnings) {
        <div class="flex flex-col gap-3">
          @for (warning of warnings.general; track warning.id) {
            <app-message color="red"><app-moon-warning-text [warning]="warning" /></app-message>
          }
          @if (warnings.books.length) {
            <ul class="m-0 flex max-h-96 list-none flex-col divide-y divide-border overflow-y-auto p-0 text-sm" tabindex="0" [attr.aria-label]="t('warnings.title')">
              @for (warning of warnings.books; track warning.id) {
                <li class="flex flex-col gap-1 py-2">
                  <div class="flex flex-wrap items-baseline gap-x-2">
                    <a class="font-medium text-text-strong underline-offset-2 hover:underline" [routerLink]="['/book', warning.bookId]">{{ warning.bookTitle || warning.fileName }}</a>
                    <time class="text-text-secondary" [attr.datetime]="warning.createdAt">{{ warning.createdAt | date: 'medium' }}</time>
                  </div>
                  <app-moon-warning-text [warning]="warning" />
                </li>
              }
            </ul>
          } @else if (!warnings.general.length) {
            <p class="m-0 text-sm text-text-secondary">{{ t('warnings.empty') }}</p>
          }
        </div>
      } @else if (query.isError()) {
        <div class="flex flex-wrap items-center gap-3">
          <app-message color="red">{{ t('warnings.loadError') }}</app-message>
          <app-button size="sm" [label]="t('retry')" (clicked)="query.refetch()" />
        </div>
      } @else {
        <p class="m-0 text-sm text-text-secondary" role="status">{{ t('warnings.loading') }}</p>
      }
    </ng-container>
  `,
})
export class MoonWarningOverviewComponent {
  private readonly queries = inject(MoonSyncQueryService);
  protected readonly query = injectQuery(() => this.queries.warnings());
}
