/** How far into a PDF a page is, in percent with one decimal: with that page read. */
export function percentageOf(page: number, pages: number): number {
  return pages > 0 ? Math.round((page / pages) * 1000) / 10 : 0;
}

/** The first of the pages that are shown side by side with a page. */
function firstBeside(page: number, spread: 'none' | 'odd' | 'even'): number {
  const isFirst = spread === 'none' || page === 1 || (page % 2 === 1) === (spread === 'odd');
  return isFirst ? page : page - 1;
}

/** Whether two pages are shown side by side, or are the same. In `odd` spreads the left page is an odd one, in `even` ones the first page is alone. */
export function areSideBySide(a: number, b: number, spread: 'none' | 'odd' | 'even'): boolean {
  return firstBeside(a, spread) === firstBeside(b, spread);
}

/**
 * The page to open when only the percentage is known. `PdfPlaces.pageAt` of the backend comes to the same one, to tell that nobody has
 * read on from there.
 */
export function pageAt(percentage: number, pages: number): number {
  const tenths = Math.round(percentage * 10);
  return Math.min(Math.max(Math.round(tenths * pages / 1000), 1), pages);
}
