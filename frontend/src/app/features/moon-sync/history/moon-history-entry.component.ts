import {DecimalPipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, computed, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import {AppTagComponent} from '../../../shared/ui/tag/app-tag.component';
import type {MoonSyncHistoryEntry} from '../data/moon-sync.models';

/** What sync did with a book file, in words. */
@Component({
  selector: 'app-moon-history-entry',
  imports: [DecimalPipe, TranslocoDirective, AppTagComponent],
  host: {class: 'block'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @let entry = this.entry();
      @if (entry.dryRun) {
        <app-tag class="mr-1.5" size="sm" color="neutral" [label]="t('history.dryRun')" />
      }
      {{ t('history.result.' + textKey(), {
        moon: (entry.incomingPercent | number: '1.0-1') + '%',
        grimmory: (entry.grimmoryPercent | number: '1.0-1') + '%',
        file: entry.moonFileName
      }) }}
      @if (entry.result === 'APPLIED' && entry.grimmoryPercent !== null) {
        {{ t('history.before', {grimmory: (entry.grimmoryPercent | number: '1.0-1') + '%'}) }}
      }
      @if (entry.problem) {
        {{ t('problem.' + entry.problem) }}
      }
      @if (entry.note) {
        {{ t('history.note.' + entry.note) }}
      }
    </ng-container>
  `,
})
export class MoonHistoryEntryComponent {
  readonly entry = input.required<MoonSyncHistoryEntry>();

  protected readonly textKey = computed(() => {
    const {result, dryRun, problem} = this.entry();
    if (result === 'APPLIED') {
      return dryRun ? 'WOULD_APPLY' : 'APPLIED';
    }
    return result === 'FAILED' && !problem ? 'FAILED_IN_GRIMMORY' : result;
  });
}
