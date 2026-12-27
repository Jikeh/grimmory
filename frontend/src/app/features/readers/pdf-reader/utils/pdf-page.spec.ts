import {describe, expect, it} from 'vitest';

import {pageAt, percentageOf} from './pdf-page';

describe('pageAt', () => {
  // The cases of the backend's PdfPlacesTest.
  it.each([
    [338, 6.8, 23], [338, 0, 1], [338, 0.3, 1], [338, 100, 338], [3, 50, 2], [4, 12.5, 1], [2000, 12.3, 246], [10, 101, 10],
  ])('opens a PDF of %d pages at %d%% on page %d', (pages, percentage, page) => {
    expect(pageAt(percentage, pages)).toBe(page);
  });

  it('leads back to a page from its percentage', () => {
    const pages = Array.from({length: 338}, (_, index) => index + 1);

    expect(pages.map(page => pageAt(percentageOf(page, 338), 338))).toEqual(pages);
  });
});
