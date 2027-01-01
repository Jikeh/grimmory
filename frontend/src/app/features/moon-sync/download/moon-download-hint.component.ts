import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectQuery} from '@tanstack/angular-query';

import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';

/** Says on a book's page that the highlights of a PDF aren't on the phone as they are here, which only another download changes. Shows nothing otherwise. */
@Component({
  selector: 'app-moon-download-hint',
  imports: [TranslocoDirective, AppMessageComponent],
  host: {class: 'block', '[class.hidden]': '!outdated().length'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-2" *transloco="let t; prefix: 'moonSync.download'">
      @for (link of outdated(); track link.bookFileId) {
        <app-message color="primary">
          <p class="m-0 font-semibold">{{ t('title') }}</p>
          <p class="m-0 break-words text-text">{{ t('description', {count: link.outdatedHighlights, file: link.fileName}) }}</p>
        </app-message>
      }
    </div>
  `,
})
export class MoonDownloadHintComponent {
  private readonly queries = inject(MoonSyncQueryService);
  readonly bookId = input.required<number>();
  private readonly links = injectQuery(() => this.queries.bookLinks(this.bookId()));

  protected readonly outdated = computed(() => (this.links.data() ?? []).filter(link => link.outdatedHighlights > 0));
}
