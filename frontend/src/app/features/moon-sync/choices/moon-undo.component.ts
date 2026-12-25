import {DatePipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {ConfirmationService} from '@openng/optimus-ui/api';
import {injectMutation, injectQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {MoonSyncCommandService} from '../data/moon-sync-command.service';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {injectLatestMoonAction} from '../latest-moon-action';
import {MoonPercentPipe} from '../moon-percent.pipe';
import {MoonChoiceResultComponent} from './moon-choice-result.component';

/** Takes a book back to where it was before the last sync from Moon+. Shows nothing when there is none to undo. */
@Component({
  selector: 'app-moon-undo',
  imports: [DatePipe, MoonPercentPipe, TranslocoDirective, AppButtonComponent, MoonChoiceResultComponent],
  host: {class: 'block', '[class.hidden]': '!undoable().length && !undoneHere()'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-1.5" *transloco="let t; prefix: 'moonSync'">
      @for (entry of undoable(); track entry.id) {
        @let moon = entry.incomingPercent | moonPercent;
        @let grimmory = entry.grimmoryPercent | moonPercent;
        <div class="flex flex-wrap items-center gap-x-3 gap-y-1 text-text-secondary">
          @if ($count > 1) {
            <span class="break-words font-medium">{{ entry.fileName }}</span>
          }
          <span>{{ t('choice.takenOver', {moon, date: entry.createdAt | date: 'short'}) }}</span>
          <app-button size="sm" [label]="t('choice.undo', {grimmory})" [loading]="undo.isPending()" (clicked)="confirmUndo(entry.id, grimmory)" />
        </div>
      }
      @if (undoneHere()) {
        <app-moon-choice-result [entries]="undo.data()" [failed]="undo.isError()" />
      }
    </div>
  `,
})
export class MoonUndoComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  private readonly confirmation = inject(ConfirmationService);
  private readonly transloco = inject(TranslocoService);
  readonly bookId = input.required<number>();
  private readonly choices = injectQuery(() => this.queries.choices(this.bookId()));
  protected readonly undo = injectMutation(() => this.commands.decide());

  protected readonly undoable = computed(() => this.choices.data()?.undoable ?? []);
  private readonly latestAction = injectLatestMoonAction(this.bookId);
  protected readonly undoneHere = computed(() => this.undo.variables()?.bookId === this.bookId() && !this.undo.isPending()
    && this.undo.submittedAt() >= this.latestAction());

  protected confirmUndo(entryId: number, grimmory: string): void {
    const bookId = this.bookId();
    this.confirmation.confirm({
      header: this.transloco.translate('moonSync.choice.undoHeader'),
      message: this.transloco.translate('moonSync.choice.undoMessage', {grimmory}),
      icon: 'pi pi-exclamation-triangle',
      acceptLabel: this.transloco.translate('moonSync.choice.undo', {grimmory}),
      rejectLabel: this.transloco.translate('common.cancel'),
      accept: () => this.undo.mutate({bookId, entryId, choice: 'undo'}),
    });
  }
}
