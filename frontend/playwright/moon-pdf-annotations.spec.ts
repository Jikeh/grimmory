import {expect, type Page, test} from '@playwright/test';

import {createPdfScenario, openPdf} from './moon-jump-prompt-pdf.fixture';

type Annotation = ReturnType<typeof highlight>;
type Changes = {created: Annotation[]; updated: Annotation[]; deleted: string[]};

const DATE = '2027-01-01T12:00:00.000Z';
/** Longer than the reader waits before it saves. */
const savedByNow = (page: Page) => page.waitForTimeout(3000);

function highlight(id: string, y: number, contents: string, strokeColor = '#FFFF00') {
  const rect = {origin: {x: 40, y}, size: {width: 200, height: 14}};
  return {annotation: {id, type: 9, pageIndex: 0, rect, segmentRects: [rect], strokeColor, color: strokeColor, opacity: 0.4, contents, created: DATE, modified: DATE, custom: {text: 'words'}}};
}

/** A PDF with some annotations, and a sync of its highlights that comes to an end when the test says so. */
async function openWith(page: Page, ...stored: Annotation[]) {
  const scenario = createPdfScenario();
  scenario.pdfProgress = {page: 1, percentage: 2.5};
  scenario.sync = {synced: false, waitSeconds: 0, highlights: true};
  const server = {stored, saves: [] as {method: string; body: Changes}[]};
  let endSync = () => {};
  const ended = new Promise<void>(resolve => {
    endSync = resolve;
  });
  await openPdf(page, scenario, async () => {
    await page.route('**/api/v1/pdf-annotations/book/1', async route => {
      const request = route.request();
      if (request.method() === 'GET') {
        await route.fulfill({json: {data: JSON.stringify({format: 'embedpdf', version: 1, annotations: server.stored})}});
        return;
      }
      server.saves.push({method: request.method(), body: request.postDataJSON() as Changes});
      await route.fulfill({status: 204});
    });
    await page.route('**/reader/highlights', async route => {
      await ended;
      await route.fulfill({json: [{kind: 'HIGHLIGHTS', direction: 'TO_GRIMMORY', result: 'APPLIED', dryRun: false}]});
    });
    await page.route('**/api/v1/moon-sync/**/links', route => route.fulfill({json: []}));
  });
  await expect(page.locator('embedpdf-container')).toBeVisible();
  await page.mouse.move(600, 5);
  await page.getByRole('button', {name: 'Contents'}).first().click();
  await page.getByRole('button', {name: 'Annotations'}).first().click();
  return {server, endSync};
}

const list = (page: Page) => page.locator('.highlight-item');

test.describe('annotations of a PDF in the viewer itself', () => {
  test('opening it saves none of those that it only loaded', async ({page}) => {
    const {server} = await openWith(page, highlight('a', 100, 'First'), highlight('b', 200, 'Second'));

    await expect(list(page)).toHaveCount(2);
    await savedByNow(page);
    expect(server.saves).toEqual([]);
  });

  test('shows what a sync did meanwhile, and then saves only what someone does', async ({page}) => {
    const {server, endSync} = await openWith(page, highlight('a', 100, 'First'), highlight('b', 200, 'Second'), highlight('c', 300, 'Third'));
    await expect(list(page)).toHaveCount(3);

    server.stored = [highlight('a', 100, 'First, edited on the phone', '#00AAFF'), highlight('c', 300, 'Third'), highlight('d', 400, 'From the phone')];
    endSync();

    await expect(list(page)).toHaveText([/First, edited on the phone/, /Third/, /From the phone/]);
    await savedByNow(page);
    expect(server.saves).toEqual([]);

    await list(page).filter({hasText: 'Third'}).getByRole('button').click();
    await expect.poll(() => server.saves.length).toBeGreaterThan(0);
    await savedByNow(page);
    expect(server.saves).toEqual([{method: 'PATCH', body: {created: [], updated: [], deleted: ['c']}}]);
  });

  test('saves what someone draws, and nothing else', async ({page}) => {
    const {server} = await openWith(page, highlight('a', 100, 'First'));
    await expect(list(page)).toHaveCount(1);
    await page.keyboard.press('Escape');

    await page.mouse.move(600, 5);
    await page.getByRole('button', {name: 'Free Draw'}).click();
    await page.mouse.move(700, 300);
    await page.mouse.down();
    await page.mouse.move(760, 340, {steps: 8});
    await page.mouse.up();

    await expect.poll(() => server.saves.length, {timeout: 10_000}).toBeGreaterThan(0);
    await savedByNow(page);
    const [{method, body}] = server.saves;
    expect(method).toBe('PATCH');
    expect(body.created.map(({annotation}) => annotation.type)).toEqual([15]);
    expect({updated: body.updated, deleted: body.deleted}).toEqual({updated: [], deleted: []});
    expect(server.saves.flatMap(save => save.body.created).some(({annotation}) => annotation.id === 'a')).toBe(false);
  });
});
