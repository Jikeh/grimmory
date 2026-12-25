import type {MoonSyncHistoryEntry, MoonSyncResult} from './data/moon-sync.models';

/** `MoonProgressService.START_OF_BOOK` of the backend, in percent. */
const START_OF_BOOK = 1;

/** Which text says why a position was left alone. Before V154 that was any that was more than 5% behind, not only the start. */
export function skippedAs({result, incomingPercent}: Pick<MoonSyncHistoryEntry, 'result' | 'incomingPercent'>): MoonSyncResult | 'FAR_BACK' {
  return result === 'BACKWARDS' && (incomingPercent ?? 0) > START_OF_BOOK ? 'FAR_BACK' : result;
}
