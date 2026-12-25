import {expect, type Page, test} from '@playwright/test';

import {createMoonJumpScenario, openBook} from './moon-jump-prompt.fixture';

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
    expect(requests.openings).toEqual([scenario.epubProgress]);
    expect(requests.savedSection()).toBeNull();

    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();

    await expect(prompt(page)).toBeHidden();
    await expect.poll(requests.savedSection).toBe(20);
    expect(requests.answers).toEqual(['jump']);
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
    await expect.poll(requests.savedSection).toBe(2);
    await expect(prompt(page)).toBeHidden();

    answer();
    await page.getByRole('button', {name: 'Jump to 48.7%'}).click();

    await expect(prompt(page)).toBeHidden();
    await expect.poll(requests.savedSection).toBe(20);
  });
});
