import type {MoonBookLink} from './data/moon-sync.models';

/** Whether Moon+ is worth asking for a book: it is linked, or could be by now, and there is something to sync. */
export function canPull(links: readonly MoonBookLink[]): boolean {
  return links.some(link => link.synced && link.state !== 'NO_ACCESS');
}

/** Whether there is something to sync for a book, by the links of its files. */
export function canSync(links: readonly MoonBookLink[]): boolean {
  return links.some(link => link.synced && link.moonFileName !== null && link.state !== 'NO_ACCESS');
}
