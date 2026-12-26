import {ChangeDetectionStrategy, Component, computed, effect, inject} from '@angular/core';
import {toSignal} from '@angular/core/rxjs-interop';
import {ActivatedRoute} from '@angular/router';
import {TranslocoDirective, translateSignal} from '@jsverse/transloco';
import {injectQuery} from '@tanstack/angular-query';
import {map} from 'rxjs';

import {AppPageHeaderComponent} from '../../../shared/layout/page-header/app.page-header.component';
import type {PageHeader} from '../../../shared/layout/page-header/page-header.service';
import {PageTitleService} from '../../../shared/service/page-title.service';
import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {BookService} from '../../book/service/book.service';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {MoonInspectionComponent} from './moon-inspection.component';

/** Shows an admin both sides of a book's sync and the steps between them, to find out why a place is wrong. Changes nothing. */
@Component({
  selector: 'app-moon-inspect-page',
  imports: [TranslocoDirective, AppButtonComponent, AppMessageComponent, AppPageHeaderComponent, MoonInspectionComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="app-page" *transloco="let t; prefix: 'moonSync'">
      <app-page-header [pageHeader]="pageHeader()">
        <app-button [label]="t('inspect.refresh')" [loading]="query.isFetching()" (clicked)="query.refetch()" />
      </app-page-header>
      <p class="m-0 max-w-3xl text-sm text-text-secondary">{{ t('inspect.description') }}</p>
      @if (query.isPending()) {
        <p class="m-0 text-sm text-text-secondary" role="status">{{ t('inspect.loading') }}</p>
      } @else if (query.isError()) {
        <app-message color="red">{{ t('inspect.loadError') }}</app-message>
      } @else {
        @for (inspection of query.data(); track inspection.bookFileId) {
          <app-moon-inspection [inspection]="inspection" />
        } @empty {
          <p class="m-0 text-sm text-text-secondary">{{ t('inspect.empty') }}</p>
        }
      }
    </div>
  `,
})
export class MoonInspectPageComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly bookService = inject(BookService);
  private readonly pageTitle = inject(PageTitleService);
  private readonly route = inject(ActivatedRoute);

  private readonly bookId = toSignal(this.route.paramMap.pipe(map(params => Number(params.get('bookId')))), {requireSync: true});
  protected readonly query = injectQuery(() => this.queries.inspection(this.bookId()));
  private readonly book = injectQuery(() => this.bookService.bookDetailQueryOptions(this.bookId(), true));

  private readonly title = translateSignal('moonSync.inspect.title');
  protected readonly pageHeader = computed<PageHeader>(() => {
    const book = this.book.data();
    const name = book?.metadata?.title || book?.primaryFile?.fileName;
    return {
      title: this.title(),
      breadcrumbs: name ? [{label: name, commands: ['/book', this.bookId()]}] : [],
    };
  });

  constructor() {
    effect(() => this.pageTitle.setPageTitle(this.title()));
  }
}
