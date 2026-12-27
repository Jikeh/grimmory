/** How far into a PDF a page is, in percent with one decimal: with that page read. */
export function percentageOf(page: number, pages: number): number {
  return pages > 0 ? Math.round((page / pages) * 1000) / 10 : 0;
}

/**
 * The page to open when only the percentage is known. `PdfPlaces.pageAt` of the backend comes to the same one, to tell that nobody has
 * read on from there.
 */
export function pageAt(percentage: number, pages: number): number {
  const tenths = Math.round(percentage * 10);
  return Math.min(Math.max(Math.round(tenths * pages / 1000), 1), pages);
}
