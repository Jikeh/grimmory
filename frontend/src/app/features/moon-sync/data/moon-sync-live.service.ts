import {DestroyRef, inject, Service} from '@angular/core';
import {takeUntilDestroyed} from '@angular/core/rxjs-interop';
import {TranslocoService} from '@jsverse/transloco';
import {MessageService} from '@openng/optimus-ui/api';
import {QueryClient} from '@tanstack/angular-query';

import {RxStompService} from '../../../shared/websocket/rx-stomp.service';
import {failureTextKey} from '../failure-text';
import {moonSyncQueryKeys} from './moon-sync-query-keys';
import type {MoonSyncFailure} from './moon-sync.models';

/** What the server says about sync by itself: only to the linked user and admins. */
@Service()
export class MoonSyncLiveService {
  private readonly rxStomp = inject(RxStompService);
  private readonly queryClient = inject(QueryClient);
  private readonly messages = inject(MessageService);
  private readonly t = inject(TranslocoService);
  private readonly destroyRef = inject(DestroyRef);
  private isListening = false;

  listen(): void {
    if (this.isListening) {
      return;
    }
    this.isListening = true;
    this.rxStomp.watch('/user/queue/moon-sync-warnings').pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.refresh());
    this.rxStomp.watch('/user/queue/moon-sync-failed').pipe(takeUntilDestroyed(this.destroyRef)).subscribe(({body}) => {
      // SAFETY: the server sends nothing else to this queue.
      this.tell(JSON.parse(body) as MoonSyncFailure);
    });
  }

  /** Warnings can have changed, also while the connection was lost. What can be chosen about a book then has, too. */
  refresh(): void {
    void this.queryClient.invalidateQueries({queryKey: moonSyncQueryKeys.warnings()});
    void this.queryClient.invalidateQueries({queryKey: moonSyncQueryKeys.histories()});
  }

  /** That a sync failed which this user started, also by closing a book, when no page waits for the answer. */
  private tell(failure: MoonSyncFailure): void {
    const {book, moonFileName, problem} = failure;
    const what = this.t.translate(`moonSync.history.${failureTextKey(failure)}`, {file: moonFileName});
    this.messages.add({
      severity: 'error',
      summary: this.t.translate('moonSync.warnings.failed', {book}),
      detail: problem ? `${what} ${this.t.translate(`moonSync.problem.${problem}`)}` : what,
    });
  }
}
