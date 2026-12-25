import type {MoonBookLink} from './data/moon-sync.models';

/** Whether there is something to sync for a book, by the links of its files. */
export function canSync(links: readonly MoonBookLink[]): boolean {
  return links.some(link => link.synced && link.moonFileName !== null && link.state !== 'NO_ACCESS');
}
