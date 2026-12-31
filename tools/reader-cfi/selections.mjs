// The CFIs that Grimmory's reader gives the highlights that a phone made, for MoonCfiConverterDeviceTest: runs the reader's own code
// (frontend/src/assets/foliate) in headless Chromium, and selects the same words. See README.md.
//
//   node selections.mjs <foliate folder> <device captures folder> <books folder>

import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { booksIn, serve } from './reader.mjs';

const [foliate, captures, books] = process.argv.slice(2);

/** In the page: where each text is in the book, in reading order. */
async function select({ name, texts }) {
  await import('/foliate/view.js');
  const view = document.createElement('foliate-view');
  document.body.append(view);
  await view.open(new File([await (await fetch(`/books/${encodeURIComponent(name)}`)).blob()], name));
  const found = texts.map(() => []);
  for (let index = 0; index < view.book.sections.length; index++) {
    await view.goTo(index);
    const doc = view.renderer.getContents().find((content) => content.index === index)?.doc;
    if (!doc?.body) {
      continue;
    }
    const nodes = [];
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_CDATA_SECTION);
    while (walker.nextNode()) {
      nodes.push(walker.currentNode);
    }
    const whole = nodes.map((node) => node.data).join('');
    /** The end of a selection is in the text that has its last character. */
    const place = (offset, isEnd) => {
      let start = 0;
      for (const node of nodes) {
        if (offset < start + node.data.length || isEnd && offset === start + node.data.length) {
          return [node, offset - start];
        }
        start += node.data.length;
      }
      throw new Error(`nothing at ${offset}`);
    };
    texts.forEach((text, i) => {
      for (let at = whole.indexOf(text); at >= 0; at = whole.indexOf(text, at + 1)) {
        const range = doc.createRange();
        range.setStart(...place(at, false));
        range.setEnd(...place(at + text.length, true));
        found[i].push({ cfi: view.getCFI(index, range), before: whole.slice(Math.max(0, at - 30), at).replace(/\s+/g, ' ') });
      }
    });
  }
  return found;
}

const names = new Map(booksIn(books).map((name) => [createHash('sha256').update(readFileSync(join(books, name))).digest('hex'), name]));
const server = await serve(foliate, books);
const browser = await chromium.launch();
try {
  for (const file of readdirSync(captures).filter((each) => each.endsWith('.json'))) {
    const fixture = JSON.parse(readFileSync(join(captures, file), 'utf8'));
    const name = names.get(fixture.book?.sha256);
    const highlights = (fixture.captures ?? []).filter(({ kind, text }) => kind === 'probe' && text && !text.includes('\n'));
    if (!name || highlights.length === 0) {
      continue;
    }
    const page = await browser.newPage();
    await page.goto(server.url);
    const found = await page.evaluate(select, { name, texts: highlights.map(({ text }) => text) });
    highlights.forEach(({ id }, i) => {
      const which = `${file.replace('.json', '')} ${id}`;
      found[i].forEach(({ cfi, before }) => console.log(`${which} ${cfi} after "${before}"`));
      if (found[i].length === 0) {
        console.log(`${which} isn't there`); // or goes over two texts of the phone's that the reader has something between
      }
    });
    await page.close();
  }
} finally {
  await browser.close();
  server.close();
}
