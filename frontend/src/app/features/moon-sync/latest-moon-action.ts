import {computed, type Signal} from '@angular/core';
import {injectMutationState} from '@tanstack/angular-query';

import {moonSyncCommandKeys} from './data/moon-sync-command-keys';
import type {MoonBookSync, MoonHighlightRestoration, MoonSyncDecision} from './data/moon-sync.models';

/**
 * When a book was last synced or decided about on its page, or one of its highlights brought back, whichever part of the page that was. What came of anything
 * earlier is out of date.
 */
export function injectLatestMoonAction(bookId: Signal<number>): Signal<number> {
  const syncs = injectMutationState(() => ({filters: {mutationKey: moonSyncCommandKeys.syncBook(), status: 'success'}, select: ({state}) => state}));
  const decisions = injectMutationState(() => ({filters: {mutationKey: moonSyncCommandKeys.decide(), status: 'success'}, select: ({state}) => state}));
  const restorations = injectMutationState(() =>
    ({filters: {mutationKey: moonSyncCommandKeys.restoreHighlight(), status: 'success'}, select: ({state}) => state}));
  return computed(() => Math.max(0, ...[...syncs(), ...decisions(), ...restorations()]
    .filter(({variables}) => {
      // SAFETY: syncBook(), decide() and restoreHighlight(), which alone have these keys, are always given one of these.
      const action = variables as MoonBookSync | MoonSyncDecision | MoonHighlightRestoration;
      return action.bookId === bookId();
    })
    .map(action => action.submittedAt)));
}

/** The part of a mutation that says which book was last synced or decided about with it. */
interface Action {
  readonly variables: Signal<{readonly bookId: number} | undefined>;
  readonly isPending: Signal<boolean>;
  readonly submittedAt: Signal<number>;
}

/** Whether what came of an action is still to be said on a book's page. */
export function injectIsLatestMoonAction(action: Action, bookId: Signal<number>): Signal<boolean> {
  const latest = injectLatestMoonAction(bookId);
  return computed(() => action.variables()?.bookId === bookId() && !action.isPending() && action.submittedAt() >= latest());
}
