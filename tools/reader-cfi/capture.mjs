// The CFIs Grimmory's reader makes itself, for ReaderCaptureTest: runs the reader's own code
// (frontend/src/assets/foliate) in headless Chromium on every EPUB of a folder. See README.md.
//
//   node capture.mjs <foliate folder> <books folder> <output folder>

import { createHash } from 'node:crypto';
import { createReadStream, existsSync, readdirSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { join } from 'node:path';
import { chromium } from 'playwright-core';

const [foliate, books, out] = process.argv.slice(2);
/** Texts written out in full from a file: all of a short one, every hundredth of a longer one. The digest covers all. */
const ALL_UP_TO = 40;
const EVERY = 100;

const server = createServer((request, response) => {
  const path = decodeURIComponent(new URL(request.url, 'http://localhost').pathname);
  if (path === '/') {
    response.setHeader('content-type', 'text/html');
    response.end('<!doctype html>');
    return;
  }
  const [, root, ...rest] = path.split('/');
  const file = join(root === 'books' ? books : foliate, ...rest);
  if (!existsSync(file)) {
    response.statusCode = 404;
    response.end();
    return;
  }
  response.setHeader('content-type', file.endsWith('.js') ? 'text/javascript' : 'application/octet-stream');
  createReadStream(file).pipe(response);
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));

/** In the page: per spine file, the media type it ends up with and [CFI, first characters] of each text to be seen. */
async function readerTexts(name) {
  const { makeBook } = await import('/foliate/view.js');
  const { fromRange, joinIndir } = await import('/foliate/epubcfi.js');
  const blob = await (await fetch(`/books/${encodeURIComponent(name)}`)).blob();
  const book = await makeBook(new File([blob], 'book.epub'));
  const files = [];
  for (const section of book.sections) {
    const url = await section.load();
    if (!url) { // not in the zip
      files.push({ type: null, texts: [] });
      continue;
    }
    const loaded = await (await fetch(url)).blob();
    const document = new DOMParser().parseFromString(await loaded.text(), loaded.type);
    const texts = [];
    if (!document.body) { // SVG
      files.push({ type: loaded.type, texts });
      continue;
    }
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_CDATA_SECTION);
    while (walker.nextNode()) {
      const { currentNode: node } = walker;
      const { localName, namespaceURI } = node.parentNode;
      const hidden = namespaceURI === 'http://www.w3.org/1999/xhtml' && (localName === 'script' || localName === 'style');
      const shown = node.data.search(/\S/);
      if (!hidden && shown >= 0) {
        const range = document.createRange();
        range.setStart(node, shown);
        range.collapse(true);
        texts.push([joinIndir(section.cfi, fromRange(range)), node.data.slice(shown, shown + 40)]);
      }
    }
    files.push({ type: loaded.type, texts });
  }
  return files;
}

const browser = await chromium.launch();
try {
  const page = await browser.newPage();
  await page.goto(`http://127.0.0.1:${server.address().port}/`);
  for (const name of readdirSync(books).filter((file) => file.toLowerCase().endsWith('.epub')).sort()) {
    const files = await page.evaluate(readerTexts, name);
    const lines = files.map(({ type, texts }) => JSON.stringify({
      type,
      count: texts.length,
      sha256: createHash('sha256').update(texts.map(([cfi, text]) => `${cfi}\t${text}\n`).join('')).digest('hex'),
      texts: texts.map(([cfi, text], i) => [i, cfi, text]).filter(([i]) => texts.length <= ALL_UP_TO || i % EVERY === 0),
    }));
    writeFileSync(join(out, name.replace(/epub$/i, 'json')), `[\n${lines.join(',\n')}\n]\n`);
    console.log(`${name}: ${files.length} files`);
  }
} finally {
  await browser.close();
  server.close();
}
