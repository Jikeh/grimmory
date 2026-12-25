import type {MoonSyncHistoryEntry, MoonSyncResult} from './data/moon-sync.models';

/** Which text says why a position was left alone. Before V154 that was any that was more than 5% behind, not only the start. */
export function skippedAs({result, incomingPercent}: MoonSyncHistoryEntry): MoonSyncResult | 'FAR_BACK' {
  return result === 'BACKWARDS' && (incomingPercent ?? 0) > 1 ? 'FAR_BACK' : result;
}
