import {expect, type Page, test} from '@playwright/test';

import {createPdfScenario, openPdf} from './moon-jump-prompt-pdf.fixture';

const prompt = (page: Page) => page.getByRole('dialog', {name: 'Moon+ is at another place in this book'});
/** For anything that the viewer still does once it shows the page. */
const settled = (page: Page) => page.waitForTimeout(1500);

test.describe('opening a PDF while Moon+ is further', () => {
  test('asks before the PDF opens, and jumps to Moon+\'s page', async ({page}) => {
    const requests = await openPdf(page, createPdfScenario());

    await expect(prompt(page)).toBeFocused();
    await expect(prompt(page)).toContainText('50%');
    await expect(prompt(page)).toContainText('Page 20');
    await expect(prompt(page)).toContainText('Page 5');
    expect(requests.openings).toEqual([{cfi: null, page: 5, percentage: 12.5}]);
    await settled(page);
    expect(requests.savedPages).toEqual([]);

    await page.getByRole('button', {name: 'Jump to page 20'}).click();

    await expect(prompt(page)).toBeHidden();
    await expect.poll(() => requests.savedPages.length).toBeGreaterThan(0);
    await settled(page);
    expect(requests.savedPages).toEqual([20]);
    expect(requests.answers).toEqual(['jump']);
  });

  test('stays on Grimmory\'s page', async ({page}) => {
    const requests = await openPdf(page, createPdfScenario());

    await page.getByRole('button', {name: 'Stay on page 5'}).click();

    await expect.poll(() => requests.savedPages.length).toBeGreaterThan(0);
    await settled(page);
    expect(requests.savedPages).toEqual([5]);
    expect(requests.answers).toEqual(['stay']);
  });

  test('opens the page that a percentage comes to', async ({page}) => {
    const scenario = createPdfScenario();
    scenario.pdfProgress = {page: null, percentage: 30};
    scenario.moon = {...scenario.moon, page: null};
    const requests = await openPdf(page, scenario);

    await page.getByRole('button', {name: 'Stay at 12.5%'}).click();

    await expect.poll(() => requests.savedPages.length).toBeGreaterThan(0);
    await settled(page);
    expect(requests.savedPages).toEqual([12]);
  });

  test('opens the PDF first when it never waits, and saves no page before it was answered', async ({page}) => {
    const scenario = createPdfScenario();
    scenario.sync.waitSeconds = 0;
    const requests = await openPdf(page, scenario);

    await expect(prompt(page)).toBeVisible();
    await expect(page.locator('embedpdf-container')).toBeVisible();
    await settled(page);
    expect(requests.savedPages).toEqual([]);

    await page.getByRole('button', {name: 'Jump to page 20'}).click();

    await expect.poll(() => requests.savedPages.at(-1)).toBe(20);
    await settled(page);
    expect(requests.savedPages).toEqual([20]);
  });

  /** Whichever of the two that are side by side the reader takes for the page: another one than was opened would be sent to Moon+. */
  for (const pageSpread of ['off', 'even', 'odd']) {
    for (const pageZoom of ['page-fit', 'page-width']) {
      test(`saves the page that it opens, with pages side by side: ${pageSpread}, ${pageZoom}`, async ({page}) => {
        const scenario = createPdfScenario();
        scenario.pdfReaderSetting = {pageSpread, pageZoom};
        const requests = await openPdf(page, scenario);

        await page.getByRole('button', {name: 'Jump to page 20'}).click();

        await expect.poll(() => requests.savedPages.length).toBeGreaterThan(0);
        await settled(page);
        expect(new Set(requests.savedPages)).toEqual(new Set([20]));
      });
    }
  }
});
