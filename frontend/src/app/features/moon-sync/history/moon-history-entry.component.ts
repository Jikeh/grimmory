import {ChangeDetectionStrategy, Component, computed, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import {AppTagComponent} from '../../../shared/ui/tag/app-tag.component';
import type {MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {failureTextKey} from '../failure-text';
import {MoonPercentPipe} from '../moon-percent.pipe';
import {skippedAs} from '../skipped-as';
import {MoonHighlightChangesComponent} from './moon-highlight-changes.component';

/** What sync did with a book file, in words. */
@Component({
  selector: 'app-moon-history-entry',
  imports: [MoonHighlightChangesComponent, MoonPercentPipe, TranslocoDirective, AppTagComponent],
  host: {class: 'block'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @let entry = this.entry();
      @if (entry.dryRun) {
        <app-tag class="mr-1.5" size="sm" color="neutral" [label]="t('history.dryRun')" />
      }
      @let moon = entry.incomingPercent | moonPercent;
      @let grimmory = entry.grimmoryPercent | moonPercent;
      @if (entry.result === 'NO_MOON_FILE') {
        {{ t('history.highlights.toMoon.NO_MOON_FILE', {count: entry.highlights?.leftOut}) }}
      } @else if (entry.highlights) {
        <app-moon-highlight-changes [changes]="entry.highlights" [toMoon]="entry.direction === 'TO_MOON'" [dryRun]="entry.dryRun" />
      } @else {
        {{ t('history.' + textKey(), {moon, grimmory, file: entry.moonFileName}) }}
      }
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
    const {kind, direction, result, dryRun, problem} = this.entry();
    if (kind === 'LINK' && result === 'APPLIED') {
      return 'toMoon.RENAMED';
    }
    const texts = direction === 'TO_MOON' ? 'toMoon.' : 'result.';
    if (result === 'APPLIED' || result === 'KEPT' || result === 'UNDONE') {
      return texts + (dryRun ? 'WOULD_BE_' : '') + result;
    }
    if (result === 'BACKWARDS') {
      return texts + skippedAs(this.entry());
    }
    return result === 'FAILED' || result === 'UNREADABLE' ? failureTextKey({kind, direction, result, problem}) : texts + result;
  });
}
