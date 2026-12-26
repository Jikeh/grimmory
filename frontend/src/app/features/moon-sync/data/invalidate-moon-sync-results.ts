import type {QueryClient} from '@tanstack/angular-query';

import {moonSyncQueryKeys} from './moon-sync-query-keys';

/** What any sync can change: the history, what can be chosen about a book, and the warnings. */
export async function invalidateMoonSyncResults(client: QueryClient): Promise<void> {
  await Promise.all([
    client.invalidateQueries({queryKey: moonSyncQueryKeys.histories()}),
    client.invalidateQueries({queryKey: moonSyncQueryKeys.warnings()}),
  ]);
}
