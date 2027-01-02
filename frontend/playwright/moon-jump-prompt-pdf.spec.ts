import {expect, type Page, test} from '@playwright/test';

import {createPdfScenario, openPdf} from './moon-jump-prompt-pdf.fixture';
import {switchTabs} from './moon-jump-prompt.fixture';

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
    expect(requests.openings).toEqual([{cfi: null, page: 5, percentage: 12.5, stayedOpen: false}]);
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
    scenario.pdfProgress = {page: null, percentage: 80, percentageInFile: 30};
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

  /** Slides in a tall window: several are shown at once, and the viewer names another one than was opened. */
  for (const [width, height] of [[412, 915], [900, 1300]] as const) {
    test(`saves only the page that it opens when several fit in the window: ${width}x${height}`, async ({page}) => {
      await page.setViewportSize({width, height});
      const scenario = createPdfScenario();
      scenario.pageSize = [960, 540];
      const requests = await openPdf(page, scenario);

      await page.getByRole('button', {name: 'Jump to page 20'}).click();

      await expect.poll(() => requests.savedPages.length).toBeGreaterThan(0);
      await settled(page);
      expect(requests.savedPages).toEqual([20]);

      await page.mouse.move(width / 2, height / 2);
      await page.mouse.wheel(0, 2000);
      await expect.poll(() => requests.savedPages.at(-1), 'reading on').toBeGreaterThan(20);
    });

    test(`takes over a place nearby when several pages fit in the window: ${width}x${height}`, async ({page}) => {
      await page.setViewportSize({width, height});
      const scenario = createPdfScenario();
      scenario.pageSize = [960, 540];
      scenario.sync.waitSeconds = 0;
      scenario.moon = {...scenario.moon, ask: false, moonPlace: '3', page: 4, percent: 10};
      let answer = () => {};
      scenario.moonAnswers = new Promise(resolve => {
        answer = resolve;
      });
      const requests = await openPdf(page, scenario);
      await expect(page.locator('embedpdf-container')).toBeVisible();
      await settled(page);
      expect(requests.savedPages).toEqual([]);

      answer();

      await expect.poll(() => requests.savedPages.length).toBeGreaterThan(0);
      await settled(page);
      expect(requests.savedPages).toEqual([4]);
    });
  }

  test.describe('with several pages in the window', () => {
    test.use({viewport: {width: 900, height: 1300}});

    /** Opened without Moon+: Grimmory is on this page. */
    const openSlides = async (page: Page, at: number) => {
      const scenario = createPdfScenario();
      scenario.pageSize = [960, 540];
      scenario.sync.synced = false;
      scenario.pdfProgress = {page: at, percentage: at * 2.5};
      const requests = await openPdf(page, scenario);
      await expect.poll(() => requests.savedPages).toEqual([at]);
      await settled(page);
      await page.mouse.move(450, 650);
      return requests;
    };

    test('saves the page that someone scrolls to, also when the viewer named it all along', async ({page}) => {
      const requests = await openSlides(page, 38);

      await page.mouse.wheel(0, 3000);
      await settled(page);
      expect(requests.savedPages.at(-1)).toBe(39);
    });

    test('saves pages while someone keeps scrolling', async ({page}) => {
      const requests = await openSlides(page, 5);

      for (let turn = 0; turn < 40; turn++) {
        await page.mouse.wheel(0, 60);
        await page.waitForTimeout(50);
      }
      expect(requests.savedPages.length).toBeGreaterThan(2);
    });

    /** The viewer goes elsewhere by itself then, and names other pages. */
    for (const button of ['Vertical Scroll', 'Page Layout', 'Rotate Page']) {
      test(`stays on its page when that is shown in another way: ${button}`, async ({page}) => {
        // Wide enough for the toolbar to have them.
        await page.setViewportSize({width: 1280, height: 1700});
        const requests = await openSlides(page, 20);

        await page.mouse.move(450, 5);
        await page.getByRole('button', {name: button}).first().click();
        await settled(page);
        expect(requests.savedPages).toEqual([20]);

        await page.mouse.move(450, 650);
        await page.mouse.wheel(0, 20);
        await settled(page);
        expect([19, 20, 21]).toContain(requests.savedPages.at(-1));
      });
    }

    const openDocumentViewer = async (page: Page) => {
      await page.mouse.move(450, 1290);
      await page.locator('.toggle-doc').click();
      const viewer = page.frameLocator('iframe');
      await viewer.locator('[data-epdf-i="page-settings-button"]').click();
      await settled(page);
      return viewer;
    };

    test('stays on its page when the window gets another width', async ({page}) => {
      const requests = await openSlides(page, 20);
      await page.mouse.click(450, 650);

      await page.setViewportSize({width: 750, height: 1200});
      await settled(page);
      expect(requests.savedPages).toEqual([20]);
    });

    /** The button keeps the focus. */
    test('saves pages turned with the keys after a click in the toolbar', async ({page}) => {
      await page.setViewportSize({width: 1280, height: 720});
      const requests = await openSlides(page, 5);
      await page.mouse.move(450, 5);
      await page.getByRole('button', {name: 'Zoom In'}).first().click();
      await settled(page);

      for (let turn = 0; turn < 4; turn++) {
        await page.keyboard.press('ArrowRight');
        await page.waitForTimeout(700);
      }
      expect(requests.savedPages.at(-1)).toBeGreaterThanOrEqual(9);
    });

    test('saves pages turned with the keys after a click in the document viewer\'s toolbar', async ({page}) => {
      const requests = await openSlides(page, 5);
      const viewer = await openDocumentViewer(page);
      await viewer.locator('[data-epdf-i="page-settings-button"]').click();
      await settled(page);

      for (let turn = 0; turn < 4; turn++) {
        await page.keyboard.press('ArrowRight');
        await page.waitForTimeout(700);
      }
      expect(requests.savedPages.at(-1)).toBeGreaterThanOrEqual(9);
    });

    test('stays on its page when the document viewer\'s own menu changes the scroll direction', async ({page}) => {
      const requests = await openSlides(page, 20);
      const viewer = await openDocumentViewer(page);

      await viewer.locator('[data-epdf-i="page-settings-menu"]').getByText('Horizontal').click();
      await settled(page);
      await page.mouse.move(450, 650);
      await page.mouse.wheel(20, 0);
      await settled(page);
      expect([19, 20, 21]).toContain(requests.savedPages.at(-1));
    });

    test('stays on its page when the document viewer\'s own menu puts pages side by side', async ({page}) => {
      const requests = await openSlides(page, 20);
      const viewer = await openDocumentViewer(page);

      await viewer.locator('[data-epdf-i="spread:odd"]').click();
      await settled(page);
      expect(new Set(requests.savedPages)).toEqual(new Set([20]));

      await page.mouse.move(450, 1290);
      await page.getByRole('button', {name: 'Next page'}).click();
      await settled(page);
      expect(requests.savedPages.at(-1)).toBe(21);
    });

    for (const [button, turned] of [['Previous page', 19], ['Next page', 21]] as const) {
      test(`turns one page from the one shown: ${button}`, async ({page}) => {
        const requests = await openSlides(page, 20);

        await page.mouse.move(450, 1290);
        await page.getByRole('button', {name: button}).click();
        await settled(page);
        expect(requests.savedPages).toEqual([20, turned]);
      });
    }
  });

  test('opens the document viewer where Moon+ is, when that is found while it loads', async ({page}) => {
    const scenario = createPdfScenario();
    scenario.sync.waitSeconds = 0;
    scenario.moon = {...scenario.moon, ask: false, moonPlace: '8', page: 9, percent: 22.5};
    let answer = () => {};
    scenario.moonAnswers = new Promise(resolve => {
      answer = resolve;
    });
    const requests = await openPdf(page, scenario);
    await expect(page.locator('embedpdf-container')).toBeVisible();
    await settled(page);
    expect(requests.savedPages).toEqual([]);

    await page.evaluate(() => {
      const messages: unknown[] = [];
      Object.assign(window, {messages});
      window.addEventListener('message', ({data}) => messages.push(data));
    });
    await page.mouse.move(600, (page.viewportSize()?.height ?? 720) - 5);
    await page.locator('.toggle-doc').click();
    answer();

    await expect.poll(() => requests.savedPages.at(-1)).toBe(9);
    await settled(page);
    await settled(page);
    const viewed = await page.evaluate(() => (window as unknown as {messages: {type: string; pageNumber?: number}[]}).messages
      .filter(({type}) => type === 'pageChange').at(-1)?.pageNumber);
    expect(viewed).toBe(9);
    expect(requests.savedPages.at(-1)).toBe(9);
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

test.describe('coming back to a PDF that stayed open', () => {
  test('asks by the page that is shown, and jumps to Moon+\'s page', async ({page}) => {
    const scenario = createPdfScenario();
    scenario.moonFirst = [null];
    const requests = await openPdf(page, scenario);
    await expect.poll(() => requests.savedPages).toEqual([5]);
    await settled(page);

    await switchTabs(page, 5);
    await switchTabs(page, 60);

    await expect(prompt(page)).toBeVisible();
    expect(requests.openings).toEqual([false, true].map(stayedOpen => ({cfi: null, page: 5, percentage: 12.5, stayedOpen})));
    await page.getByRole('button', {name: 'Jump to page 20'}).click();
    await expect.poll(() => requests.savedPages.at(-1)).toBe(20);
    await settled(page);
    expect(requests.savedPages).toEqual([5, 20]);
  });

  test('goes back from a page that was undone on the book\'s page, and on from there to one nearby', async ({page}) => {
    const scenario = createPdfScenario();
    scenario.moonFirst = [null, {undone: true, ask: false, moonPlace: null, cfi: null, page: 30, percent: 75}];
    scenario.moon = {...scenario.moon, ask: false, page: 31, percent: 77.5};
    const requests = await openPdf(page, scenario);
    await expect.poll(() => requests.savedPages).toEqual([5]);
    await settled(page);

    await switchTabs(page, 60);

    await expect.poll(() => requests.savedPages.at(-1)).toBe(31);
    await settled(page);
    expect(requests.savedPages).toEqual([5, 31]);
    expect(requests.openings.at(-1)).toEqual({cfi: null, page: 30, percentage: 75, stayedOpen: true});
  });
});
