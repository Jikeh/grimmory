import {expect, type Page, test} from '@playwright/test';

import {createMoonJumpScenario, openBook, sectionCfi, switchTabs} from './moon-jump-prompt.fixture';

const prompt = (page: Page) => page.getByRole('dialog', {name: 'Moon+ is at another place in this book'});

test.describe('opening a book while Moon+ is further', () => {
  test('asks before the book opens, and jumps to where Moon+ is', async ({page}) => {
    const scenario = createMoonJumpScenario();
    const requests = await openBook(page, scenario);

    await expect(prompt(page)).toBeVisible();
    await expect(prompt(page)).toBeFocused();
    await expect(prompt(page)).toContainText('48.7%');
    await expect(prompt(page)).toContainText('A chapter Moon+ splits');
    await expect(prompt(page)).toContainText('Saved 2 hours ago');
    expect(requests.openings).toEqual([{...scenario.epubProgress, page: null, stayedOpen: false}]);
    expect(requests.savedSection()).toBeNull();

    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();

    await expect(prompt(page)).toBeHidden();
    await expect.poll(requests.savedSection).toBe(20);
    expect(requests.answers).toEqual(['jump']);
  });

  test('turns no page before the book is where it opens', async ({page}) => {
    const scenario = createMoonJumpScenario();
    let answer = () => {};
    scenario.moonAnswers = new Promise(resolve => {
      answer = resolve;
    });
    const requests = await openBook(page, scenario);
    await expect.poll(() => requests.openings.length).toBe(1);
    // The reader has the file by now, and only waits for Moon+.
    await page.waitForTimeout(1500);
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('End');
    await page.waitForTimeout(500);
    expect(requests.hasSaved()).toBe(false);

    answer();
    await page.getByRole('button', {name: 'Stay at 7%'}).click();

    await expect.poll(requests.savedSection).toBe(2);
  });

  test('asks once a book is loaded that took longer than Moon+, and jumps', async ({page}) => {
    const scenario = createMoonJumpScenario();
    let arrive = () => {};
    scenario.sync.waitSeconds = 0;
    scenario.fileArrives = new Promise(resolve => {
      arrive = resolve;
    });
    const requests = await openBook(page, scenario);
    await expect.poll(() => requests.openings.length).toBe(1);
    await page.waitForTimeout(500);
    await expect(prompt(page)).toBeHidden();

    arrive();
    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();

    await expect.poll(requests.savedSection).toBe(20);
    expect(requests.answers).toEqual(['jump']);
  });

  test('opens the book first when it never waits, and saves no page before it asks', async ({page}) => {
    const scenario = createMoonJumpScenario();
    scenario.sync.waitSeconds = 0;
    const requests = await openBook(page, scenario);

    await expect(prompt(page)).toBeVisible();
    await expect(page.locator('foliate-view')).toBeVisible();
    await page.waitForTimeout(500);
    expect(requests.hasSaved()).toBe(false);
    await page.getByRole('button', {name: /^Stay at/}).click();

    await expect.poll(requests.savedSection).toBe(2);
    expect(requests.answers).toEqual(['stay']);
  });

  test('goes to a place nearby that was taken over, also after a new layout', async ({page}) => {
    const scenario = createMoonJumpScenario();
    let answer = () => {};
    scenario.sync.waitSeconds = 0;
    scenario.moon.ask = false;
    scenario.moonAnswers = new Promise(resolve => {
      answer = resolve;
    });
    const requests = await openBook(page, scenario);
    await expect(page.locator('foliate-view')).toBeVisible();
    await page.waitForTimeout(1500);
    await page.setViewportSize({width: 900, height: 600});
    await page.waitForTimeout(500);
    expect(requests.hasSaved()).toBe(false);

    answer();

    await expect.poll(requests.savedSection).toBe(20);
    await expect(prompt(page)).toBeHidden();
  });

  test.describe('on a touch screen', () => {
    test.use({hasTouch: true});

    test('takes a tap for the menu, not for a page', async ({page}) => {
      const scenario = createMoonJumpScenario();
      let answer = () => {};
      scenario.sync.waitSeconds = 0;
      scenario.moon.ask = false;
      scenario.moonAnswers = new Promise(resolve => {
        answer = resolve;
      });
      const requests = await openBook(page, scenario);
      await expect(page.locator('foliate-view')).toBeVisible();
      await page.waitForTimeout(1500);
      const {width, height} = page.viewportSize()!;
      await page.touchscreen.tap(width / 2, height / 2);
      await page.waitForTimeout(700);

      answer();

      await expect.poll(requests.savedSection, 'as if nobody touched it').toBe(20);
    });
  });

  test('saves no page for a new layout while it asks', async ({page}) => {
    const scenario = createMoonJumpScenario();
    scenario.sync.waitSeconds = 0;
    const requests = await openBook(page, scenario);
    await expect(prompt(page)).toBeVisible();

    await page.setViewportSize({width: 900, height: 600});
    await page.waitForTimeout(700);

    expect(requests.hasSaved()).toBe(false);
  });

  test('stays where Grimmory is', async ({page}) => {
    const requests = await openBook(page, createMoonJumpScenario());

    await page.getByRole('button', {name: 'Stay at 7%'}).click();

    await expect(prompt(page)).toBeHidden();
    await expect.poll(requests.savedSection).toBe(2);
    expect(requests.answers).toEqual(['stay']);
  });

  test('opens the book when Moon+ takes too long, and asks then', async ({page}) => {
    const scenario = createMoonJumpScenario();
    let answer = () => {};
    scenario.sync.waitSeconds = 0;
    scenario.moonAnswers = new Promise(resolve => {
      answer = resolve;
    });
    const requests = await openBook(page, scenario);
    await expect(page.locator('foliate-view')).toBeVisible();
    await page.waitForTimeout(1500);
    await expect(prompt(page)).toBeHidden();
    expect(requests.hasSaved(), 'the page that opened would count as read just now').toBe(false);
    await page.keyboard.press('ArrowRight');
    await page.waitForTimeout(500);
    expect(requests.hasSaved(), 'before Moon+ has answered').toBe(false);

    answer();
    await expect.poll(requests.hasSaved, 'the page that was turned to').toBe(true);
    const current = requests.savedCfi();
    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();

    await expect(prompt(page)).toBeHidden();
    await expect.poll(requests.savedSection).toBe(20);
    expect(requests.openings.at(-1), 'looks again, as nothing was done').toMatchObject({cfi: current});
  });
});

test.describe('coming back to a book that stayed open', () => {
  /** Moon+ had nothing new when it was opened. */
  const openAndRead = async (page: Page, scenario = createMoonJumpScenario()) => {
    scenario.moonFirst = [null, ...scenario.moonFirst];
    const requests = await openBook(page, scenario);
    await expect.poll(requests.savedSection).toBe(2);
    await page.waitForTimeout(500);
    return requests;
  };

  test('asks by the page that is shown, and jumps to where Moon+ is by now', async ({page}) => {
    const requests = await openAndRead(page);
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('ArrowRight');
    await expect.poll(requests.savedSection).toBe(3);
    await page.waitForTimeout(500);
    const shown = requests.savedCfi();

    await switchTabs(page, 5);
    await page.waitForTimeout(300);
    expect(requests.openings, 'not after a short switch').toHaveLength(1);
    await switchTabs(page, 60);

    await expect(prompt(page)).toBeVisible();
    expect(requests.openings).toHaveLength(2);
    expect(requests.openings[1]).toMatchObject({cfi: shown});
    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();
    await expect.poll(requests.savedSection).toBe(20);
  });

  test('saves no page that is turned before Moon+ has answered', async ({page}) => {
    const scenario = createMoonJumpScenario();
    const requests = await openAndRead(page, scenario);
    const opened = requests.savedCfi();
    let answer = () => {};
    scenario.moonAnswers = new Promise(resolve => {
      answer = resolve;
    });

    await switchTabs(page, 60);
    await page.keyboard.press('ArrowRight');
    await page.waitForTimeout(700);
    expect(requests.savedCfi()).toBe(opened);
    answer();
    await expect(prompt(page)).toBeVisible();
    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();

    await expect.poll(requests.savedSection).toBe(20);
  });

  test('saves the page again that someone stays on, before Moon+ is told, when Grimmory went on without it', async ({page}) => {
    const scenario = createMoonJumpScenario();
    scenario.moon = {...scenario.moon, readerPlaceKept: false};
    const requests = await openAndRead(page, scenario);
    const shown = requests.savedCfi();
    const saves: unknown[] = [];
    page.on('request', request => {
      if (/\/(progress|stay)$/.test(new URL(request.url()).pathname)) {
        saves.push(new URL(request.url()).pathname.split('/').at(-1));
      }
    });

    await switchTabs(page, 60);
    await page.getByRole('button', {name: /^Stay at/}).click();

    await expect.poll(() => saves).toEqual(['progress', 'stay']);
    expect(requests.savedCfi()).toBe(shown);
  });

  test('goes back from a place that was undone on the book\'s page, and on from there to one nearby', async ({page}) => {
    const scenario = createMoonJumpScenario();
    const back = {undone: true, ask: false, moonPlace: null, cfi: sectionCfi(10), page: null, percent: 25};
    scenario.moonFirst = [back];
    scenario.moon = {...scenario.moon, ask: false, cfi: sectionCfi(11), percent: 26};
    const requests = await openAndRead(page, scenario);

    await switchTabs(page, 60);

    await expect.poll(requests.savedSection).toBe(11);
    expect(requests.openings.at(-1)).toEqual({cfi: back.cfi, page: null, percentage: 25, stayedOpen: true});
  });
});
