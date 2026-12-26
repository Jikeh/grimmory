import type {MoonSyncHistoryEntry, MoonSyncResult} from './data/moon-sync.models';

/** Which text of the history says that a sync failed. What is wrong with Moon+'s folder has a text of its own. */
export function failureTextKey({direction, result, problem}: Pick<MoonSyncHistoryEntry, 'direction' | 'problem'> & {
  readonly result: MoonSyncResult | null;
}): string {
  if (result === 'UNREADABLE') {
    return 'result.UNREADABLE';
  }
  return `${direction === 'TO_MOON' ? 'toMoon' : 'result'}.${problem ? 'FAILED' : 'FAILED_IN_GRIMMORY'}`;
}
