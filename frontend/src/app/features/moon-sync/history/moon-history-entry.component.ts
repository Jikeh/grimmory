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
      @let moon = (entry.incomingPercent | number: '1.0-1') + '%';
      @let grimmory = (entry.grimmoryPercent | number: '1.0-1') + '%';
      {{ t('history.' + textKey(), {moon, grimmory, file: entry.moonFileName}) }}
      @if (entry.direction === 'TO_GRIMMORY' && entry.result === 'APPLIED' && entry.grimmoryPercent !== null) {
        {{ t('history.before', {grimmory}) }}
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
    const {direction, result, dryRun, problem} = this.entry();
    const texts = direction === 'TO_MOON' ? 'toMoon.' : 'result.';
    if (result === 'APPLIED' || result === 'KEPT' || result === 'UNDONE') {
      return texts + (dryRun ? 'WOULD_BE_' : '') + result;
    }
    return texts + (result === 'FAILED' && !problem ? 'FAILED_IN_GRIMMORY' : result);
  });
}
