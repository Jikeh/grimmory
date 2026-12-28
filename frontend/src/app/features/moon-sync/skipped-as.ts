import type {MoonSyncHistoryEntry, MoonSyncResult} from './data/moon-sync.models';

/** `MoonProgressService.START_OF_BOOK` of the backend, in percent. */
const START_OF_BOOK = 1;

/** `MoonPlace.isFirstPageOfPdf` of the backend: that can be a large part of a short one. */
const FIRST_PAGE_OF_PDF = '0';

/**
 * Which text says why a position was left alone. Mostly Moon+ is back at the start. Further on, it had opened a book without knowing
 * Grimmory's place, as that waited under another name. Before V154 it was any position that was more than 5% behind.
 */
export function skippedAs({result, incomingPercent, moonPlace}: Pick<MoonSyncHistoryEntry, 'result' | 'incomingPercent' | 'moonPlace'>): MoonSyncResult | 'FAR_BACK' {
  return result === 'BACKWARDS' && (incomingPercent ?? 0) > START_OF_BOOK && moonPlace !== FIRST_PAGE_OF_PDF ? 'FAR_BACK' : result;
}
