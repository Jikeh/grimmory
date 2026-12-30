import {DatePipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, computed, effect, inject} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectMutation, injectQuery, QueryClient} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../../../shared/ui/button/app-button.component';
import {invalidateAllBookCaches} from '../../../../book/service/legacy-book-cache';
import {invalidateMoonSyncResults} from '../../../../moon-sync/data/invalidate-moon-sync-results';
import {MoonSyncCommandService} from '../../../../moon-sync/data/moon-sync-command.service';
import {moonSyncQueryKeys} from '../../../../moon-sync/data/moon-sync-query-keys';
import {MoonSyncQueryService} from '../../../../moon-sync/data/moon-sync-query.service';

/** Syncs every linked book, and says how far that is, whoever or whatever started it. */
@Component({
  selector: 'app-moon-sync-all',
  imports: [DatePipe, TranslocoDirective, AppButtonComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-wrap items-center gap-x-3 gap-y-1" *transloco="let t; prefix: 'moonSync.syncAll'">
      <app-button [label]="t('action')" [loading]="start.isPending() || isRunning()" (clicked)="start.mutate()" />
      <!-- Not read out with every book. -->
      <p class="m-0 min-w-0 text-sm text-text-secondary" role="status" [attr.aria-live]="textKey() === 'running' ? 'off' : 'polite'">
        @if (run.data(); as run) {
          @if (run.startedAt) {
            {{ t(run.dryRun ? 'dryRun.' + textKey() : textKey(), {done: run.done, total: run.total, failed: run.failed, date: run.startedAt | date: 'short'}) }}
          }
        }
      </p>
    </div>
  `,
})
export class MoonSyncAllComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  private readonly queryClient = inject(QueryClient);
  protected readonly run = injectQuery(() => this.queries.syncAll());
  protected readonly start = injectMutation(() => this.commands.syncAll());
  protected readonly isRunning = computed(() => this.run.data()?.running ?? false);

  protected readonly textKey = computed(() => {
    const {running = false, done = 0, total = 0, failed = 0, problem = null, unexpected = false} = this.run.data() ?? {};
    if (running) {
      return total ? 'running' : 'linking';
    }
    if (unexpected) {
      return 'brokeOff';
    }
    if (problem || done < total) {
      return 'ended';
    }
    return failed ? 'someFailed' : 'done';
  });

  constructor() {
    /** When the last run that has ended was started: a short one can be over before it was seen running. */
    let lastEnded: string | null | undefined;
    effect(() => {
      const run = this.run.data();
      if (!run) {
        return;
      }
      const isFirstLook = lastEnded === undefined;
      const ended = run.running ? lastEnded ?? null : run.startedAt;
      if (!isFirstLook && ended !== lastEnded) {
        void this.queryClient.invalidateQueries({queryKey: moonSyncQueryKeys.links()});
        void invalidateMoonSyncResults(this.queryClient);
        // Any of them can be somewhere else now.
        void invalidateAllBookCaches(this.queryClient);
      }
      lastEnded = ended;
    });
  }
}
