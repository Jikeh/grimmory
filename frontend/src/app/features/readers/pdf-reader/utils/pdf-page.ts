/** How far into a PDF a page is, in percent with one decimal: with that page read. */
export function percentageOf(page: number, pages: number): number {
  return pages > 0 ? Math.round((page / pages) * 1000) / 10 : 0;
}

/** How pages are laid out side by side: with an odd or an even one on the left. */
export type PageSpread = 'none' | 'odd' | 'even';

/** Where turning leads from a page: to the next one or the one before, or to the first of the two that are side by side there. */
export function turnedPage(page: number, direction: 1 | -1, pages: number, spread: PageSpread): number {
  const left = spread === 'none' ? page : spread === 'odd' ? page - (page - 1) % 2 : page - page % 2;
  return Math.min(Math.max(left + direction * (spread === 'none' ? 1 : 2), 1), pages);
}

/**
 * The page to open when only the percentage is known. `PdfPlaces.pageAt` of the backend comes to the same one, to tell that nobody has
 * read on from there.
 */
export function pageAt(percentage: number, pages: number): number {
  const tenths = Math.round(percentage * 10);
  return Math.min(Math.max(Math.round(tenths * pages / 1000), 1), pages);
}
