import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectMutation, injectQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {canSync} from '../can-sync';
import {MoonSyncCommandService} from '../data/moon-sync-command.service';
import type {MoonSyncDecision} from '../data/moon-sync.models';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {injectLatestMoonAction} from '../latest-moon-action';
import {MoonPercentPipe} from '../moon-percent.pipe';
import {skippedAs} from '../skipped-as';
import {MoonChoiceResultComponent} from './moon-choice-result.component';

/** Says on a book's page that Moon+'s position was left alone, and lets someone choose. Shows nothing otherwise. */
@Component({
  selector: 'app-moon-skipped-notice',
  imports: [MoonPercentPipe, TranslocoDirective, AppButtonComponent, AppMessageComponent, MoonChoiceResultComponent],
  host: {class: 'block', '[class.hidden]': '!skipped().length && !decidedHere()'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-2" *transloco="let t; prefix: 'moonSync'">
      @for (entry of skipped(); track entry.id) {
        @let moon = entry.incomingPercent | moonPercent;
        @let grimmory = entry.grimmoryPercent | moonPercent;
        <app-message color="amber">
          <p class="m-0 font-semibold">{{ t('choice.skipped') }}</p>
          @if ($count > 1) {
            <p class="m-0 break-words font-medium">{{ entry.fileName }}</p>
          }
          <p class="m-0 text-text">{{ t('choice.reason.' + skippedAs(entry), {moon, grimmory}) }}</p>
          <div class="mt-2 flex flex-wrap gap-2">
            <app-button size="sm" [label]="t('choice.useMoon', {moon})" [disabled]="decision.isPending()" (clicked)="decide(entry.id, 'use-moon')" />
            <app-button size="sm" [label]="t('choice.keepGrimmory', {grimmory})" [disabled]="decision.isPending()" (clicked)="decide(entry.id, 'keep-grimmory')" />
          </div>
        </app-message>
      }
      @if (decidedHere()) {
        <app-moon-choice-result [entries]="decision.data()" [failed]="decision.isError()" />
      }
    </div>
  `,
})
export class MoonSkippedNoticeComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  readonly bookId = input.required<number>();
  private readonly links = injectQuery(() => this.queries.bookLinks(this.bookId()));
  private readonly choices = injectQuery(() => ({...this.queries.choices(this.bookId()), enabled: canSync(this.links.data() ?? [])}));
  protected readonly decision = injectMutation(() => this.commands.decide());

  protected readonly skipped = computed(() => this.choices.data()?.skipped ?? []);
  protected readonly skippedAs = skippedAs;
  private readonly latestAction = injectLatestMoonAction(this.bookId);
  protected readonly decidedHere = computed(() => this.decision.variables()?.bookId === this.bookId() && !this.decision.isPending()
    && this.decision.submittedAt() >= this.latestAction());

  protected decide(entryId: number, choice: MoonSyncDecision['choice']): void {
    this.decision.mutate({bookId: this.bookId(), entryId, choice});
  }
}
