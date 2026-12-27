import type {MoonSyncHistoryEntry, MoonSyncResult} from './data/moon-sync.models';

/** Which text of the history says that a sync failed. What is wrong with Moon+'s folder has a text of its own. */
export function failureTextKey({kind, direction, result, problem}: Pick<MoonSyncHistoryEntry, 'kind' | 'direction' | 'problem'> & {
  readonly result: MoonSyncResult | null;
}): string {
  const isAboutHighlights = kind === 'HIGHLIGHTS';
  if (result === 'UNREADABLE') {
    return isAboutHighlights ? 'highlights.UNREADABLE' : 'result.UNREADABLE';
  }
  const reading = isAboutHighlights ? 'highlights' : 'result';
  const sending = isAboutHighlights ? 'highlights.toMoon' : 'toMoon';
  return `${direction === 'TO_MOON' ? sending : reading}.${problem ? 'FAILED' : 'FAILED_IN_GRIMMORY'}`;
}
