import {ChangeDetectionStrategy, Component, computed, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import type {MoonSyncWarning} from '../data/moon-sync.models';
import {failureTextKey} from '../failure-text';

/** What is wrong, in words. */
@Component({
  selector: 'app-moon-warning-text',
  imports: [TranslocoDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @let problem = warning().problem;
      {{ t(textKey(), {file: warning().moonFileName}) }}
      @if (problem) {
        {{ t('problem.' + problem) }}
      }
    </ng-container>
  `,
})
export class MoonWarningTextComponent {
  readonly warning = input.required<MoonSyncWarning>();

  protected readonly textKey = computed(() => {
    const {kind, result, problem} = this.warning();
    switch (kind) {
      case 'PULL_FAILED':
        return `history.${failureTextKey({kind: 'PROGRESS', direction: 'TO_GRIMMORY', result, problem})}`;
      case 'PUSH_FAILED':
        return `history.${failureTextKey({kind: 'PROGRESS', direction: 'TO_MOON', result, problem})}`;
      case 'HIGHLIGHTS_FAILED':
        return `history.${failureTextKey({kind: 'HIGHLIGHTS', direction: 'TO_GRIMMORY', result, problem})}`;
      case 'HIGHLIGHTS_NOT_SENT':
        return `history.${failureTextKey({kind: 'HIGHLIGHTS', direction: 'TO_MOON', result, problem})}`;
      case 'PUSH_SKIPPED':
        return `warnings.kind.PUSH_SKIPPED.${result}`;
      default:
        return `warnings.kind.${kind}`;
    }
  });
}
