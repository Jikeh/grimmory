import {describe, expect, it} from 'vitest';

import {areSideBySide, pageAt, percentageOf} from './pdf-page';

describe('areSideBySide', () => {
  it.each([
    [19, 20, 'odd', true], [20, 21, 'odd', false], [1, 2, 'odd', true],
    [20, 21, 'even', true], [19, 20, 'even', false], [1, 2, 'even', false],
    [19, 20, 'none', false], [20, 20, 'none', true],
  ] as const)('%d and %d in %s spreads: %s', (a, b, spread, expected) => {
    expect(areSideBySide(a, b, spread)).toBe(expected);
    expect(areSideBySide(b, a, spread)).toBe(expected);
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
