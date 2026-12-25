import {ChangeDetectionStrategy, Component, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import type {MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {MoonHistoryEntryComponent} from '../history/moon-history-entry.component';

/** What came of something that was decided on a book's page. */
@Component({
  selector: 'app-moon-choice-result',
  imports: [TranslocoDirective, AppMessageComponent, MoonHistoryEntryComponent],
  host: {class: 'block'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @if (failed()) {
        <app-message color="red">{{ t('sync.error') }}</app-message>
      } @else if (entries(); as entries) {
        <app-message>
          @for (entry of entries; track entry.id) {
            <app-moon-history-entry [entry]="entry" />
          } @empty {
            {{ t('choice.outdated') }}
          }
        </app-message>
      }
    </ng-container>
  `,
})
export class MoonChoiceResultComponent {
  /** Undefined until something was decided. */
  readonly entries = input.required<readonly MoonSyncHistoryEntry[] | undefined>();
  readonly failed = input.required<boolean>();
}
