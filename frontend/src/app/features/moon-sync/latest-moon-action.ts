import {computed, type Signal} from '@angular/core';
import {injectMutationState} from '@tanstack/angular-query';

import {moonSyncCommandKeys} from './data/moon-sync-command-keys';
import type {MoonBookSync, MoonSyncDecision} from './data/moon-sync.models';

/**
 * When a book was last synced or decided about on its page, whichever part of the page that was. What came of anything
 * earlier is out of date.
 */
export function injectLatestMoonAction(bookId: Signal<number>): Signal<number> {
  const syncs = injectMutationState(() => ({filters: {mutationKey: moonSyncCommandKeys.syncBook(), status: 'success'}, select: ({state}) => state}));
  const decisions = injectMutationState(() => ({filters: {mutationKey: moonSyncCommandKeys.decide(), status: 'success'}, select: ({state}) => state}));
  return computed(() => Math.max(0, ...[...syncs(), ...decisions()]
    .filter(({variables}) => {
      // SAFETY: syncBook() and decide(), which alone have these keys, are always given one of these.
      const action = variables as MoonBookSync | MoonSyncDecision;
      return action.bookId === bookId();
    })
    .map(action => action.submittedAt)));
}
