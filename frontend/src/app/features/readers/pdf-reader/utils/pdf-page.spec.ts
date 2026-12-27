import {describe, expect, it} from 'vitest';

import {pageAt, percentageOf, turnedPage} from './pdf-page';

describe('turnedPage', () => {
  it.each([
    ['none', 20, 21, 19], ['none', 1, 2, 1], ['none', 40, 40, 39],
    ['odd', 19, 21, 17], ['odd', 20, 21, 17], ['odd', 1, 3, 1], ['odd', 39, 40, 37],
    ['even', 20, 22, 18], ['even', 21, 22, 18], ['even', 1, 2, 1], ['even', 2, 4, 1], ['even', 40, 40, 38],
  ] as const)('turns %s, from page %d of 40 to %d and back to %d', (spread, page, next, previous) => {
    expect([turnedPage(page, 1, 40, spread), turnedPage(page, -1, 40, spread)]).toEqual([next, previous]);
  });
});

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
