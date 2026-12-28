// The CFIs Grimmory's reader makes itself, for ReaderCaptureTest and MobiReaderCaptureTest: runs the reader's own code
// (frontend/src/assets/foliate) in headless Chromium on every EPUB and MOBI book of a folder. See README.md.
//
//   node capture.mjs <foliate folder> <books folder> <output folder>

import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { booksIn, serve } from './reader.mjs';

const [foliate, books, out] = process.argv.slice(2);
/** Texts written out in full from a file: all of a short one, every hundredth of a longer one. The digest covers all. */
const ALL_UP_TO = 40;
const EVERY = 100;

const server = await serve(foliate, books);

/** In the page: per spine file or MOBI section, its media type and [CFI, first characters] of each text to be seen. */
async function readerTexts(name) {
  const { makeBook } = await import('/foliate/view.js');
  const { fake, fromRange, joinIndir } = await import('/foliate/epubcfi.js');
  const blob = await (await fetch(`/books/${encodeURIComponent(name)}`)).blob();
  const book = await makeBook(new File([blob], name));
  // The reader shows a section in a frame like this one (paginator.js), except that it lets scripts run. In a file taken
  // as HTML, a <noscript> is then text and not elements; this frame has it as elements, and Java
  // calls such a file inexact (ReaderText.exact). No real book has been seen with one.
  const frame = document.createElement('iframe');
  frame.setAttribute('sandbox', 'allow-same-origin');
  document.body.append(frame);
  const files = [];
  for (const [index, section] of book.sections.entries()) {
    const url = await section.load?.();
    if (!url) { // not in the zip, or a MOBI section without content
      files.push({ type: null, texts: [] });
      continue;
    }
    const loaded = new Promise((resolve) => frame.addEventListener('load', resolve, { once: true }));
    frame.src = url;
    await loaded;
    const shownDocument = frame.contentDocument;
    const type = shownDocument.contentType;
    const texts = [];
    if (!shownDocument.body) { // SVG
      files.push({ type, texts });
      continue;
    }
    const walker = shownDocument.createTreeWalker(shownDocument.body, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_CDATA_SECTION);
    while (walker.nextNode()) {
      const { currentNode: node } = walker;
      const { localName, namespaceURI } = node.parentNode;
      const hidden = namespaceURI === 'http://www.w3.org/1999/xhtml' && (localName === 'script' || localName === 'style');
      const shown = node.data.search(/\S/);
      if (!hidden && shown >= 0) {
        const range = shownDocument.createRange();
        range.setStart(node, shown);
        range.collapse(true);
        // As in view.js, getCFI.
        texts.push([joinIndir(section.cfi ?? fake.fromIndex(index), fromRange(range)), node.data.slice(shown, shown + 40)]);
      }
    }
    files.push({ type, texts });
  }
  return files;
}

const browser = await chromium.launch();
try {
  const page = await browser.newPage();
  await page.goto(server.url);
  for (const name of booksIn(books)) {
    const files = await page.evaluate(readerTexts, name);
    const lines = files.map(({ type, texts }) => JSON.stringify({
      type,
      count: texts.length,
      sha256: createHash('sha256').update(texts.map(([cfi, text]) => `${cfi}\t${text}\n`).join('')).digest('hex'),
      texts: texts.map(([cfi, text], i) => [i, cfi, text]).filter(([i]) => texts.length <= ALL_UP_TO || i % EVERY === 0),
    }));
    writeFileSync(join(out, `${name.replace(/\.epub$/i, '')}.json`), `[\n${lines.join(',\n')}\n]\n`);
    console.log(`${name}: ${files.length} files or sections`);
  }
} finally {
  await browser.close();
  server.close();
}
