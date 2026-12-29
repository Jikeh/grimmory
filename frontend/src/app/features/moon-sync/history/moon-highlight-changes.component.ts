import {ChangeDetectionStrategy, Component, computed, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import type {MoonHighlightChanges} from '../data/moon-sync.models';

const COUNTS = ['added', 'changed', 'replaced', 'deleted', 'kept', 'paired', 'leftOut'] as const satisfies readonly (keyof MoonHighlightChanges)[];

/** What sync did with a book's highlights, in words, and why it left some out. */
@Component({
  selector: 'app-moon-highlight-changes',
  imports: [TranslocoDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync.history.highlights'">
      {{ t(headingKey()) }}
      @for (each of counts(); track each.text) {
        {{ t(each.text, {count: each.count}) }}{{ $last ? '.' : ',' }}
      }
      @if (changes().leftOut) {
        <ul class="m-0 list-disc pl-5 text-text-secondary">
          @for (example of changes().examples; track $index) {
            <li class="break-words">{{ t('example', {text: example.text}) }} {{ t((toMoon() ? 'toMoon.' : '') + 'problem.' + example.problem) }}</li>
          }
          @if (more()) {
            <li>{{ t('more', {count: more()}) }}</li>
          }
        </ul>
      }
    </ng-container>
  `,
})
export class MoonHighlightChangesComponent {
  readonly changes = input.required<MoonHighlightChanges>();
  readonly toMoon = input.required<boolean>();
  readonly dryRun = input.required<boolean>();

  protected readonly headingKey = computed(() => (this.toMoon() ? 'toMoon.' : '') + (this.dryRun() ? 'would' : 'done'));
  protected readonly counts = computed(() => COUNTS.filter(name => this.changes()[name] > 0)
    .map(name => ({text: this.toMoon() && (name === 'replaced' || name === 'kept') ? `toMoon.${name}` : name, count: this.changes()[name]})));
  protected readonly more = computed(() => this.changes().leftOut - this.changes().examples.length);
}
