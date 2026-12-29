// Random pages of Grimmory's reader, for ReaderPagesTest, and the places that Java made for it. See README.md.
//
//   node pages.mjs <foliate folder> <books folder> <output folder> [pages per book] [seed]
//
// Runs the reader's own code (frontend/src/assets/foliate) in headless Chromium, set up as Grimmory does it. Goes to random pages of every EPUB
// and MOBI book of the folder, and writes down what Grimmory would save there, with the text that the browser has at the place. Then it opens the
// places in <book>.places.json, if RandomPlacesTest wrote one into the output folder, and says where the reader is at another text or page.

import { existsSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { booksIn, serve } from './reader.mjs';

const [foliate, books, out, count = '10', seed = '1'] = process.argv.slice(2);
const AT_ONCE = 6;
/** Two columns, one, and a phone. */
const WINDOWS = [{ width: 1280, height: 800 }, { width: 820, height: 1180 }, { width: 412, height: 915 }];
const TOO_LONG = 120_000;

/** In the page. Everything it needs is in here. */
async function readBook({ name, count, seed, places }) {
  await import('/foliate/view.js');
  let state = seed;
  const random = () => { // mulberry32
    state = (state + 0x6D2B79F5) | 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  document.body.style.margin = '0';
  const view = document.createElement('foliate-view');
  view.style.cssText = 'display:block;width:100vw;height:100vh';
  document.body.append(view);
  const blob = await (await fetch(`/books/${encodeURIComponent(name)}`)).blob();
  await view.open(new File([blob], name));
  // As ReaderStyleService does it, with the defaults of ReaderStateService; without the colors, which don't move anything.
  if (!view.isFixedLayout) {
    for (const [key, value] of Object.entries({ 'max-column-count': 2, gap: '5%', 'max-inline-size': '720px', 'max-block-size': '1440px', margin: '40px' })) {
      view.renderer.setAttribute(key, value);
    }
    view.renderer.setStyles?.(`
      @namespace epub "http://www.idpf.org/2007/ops";
      html { font-size: 16px; line-height: 1.5; hanging-punctuation: allow-end last; orphans: 2; widows: 2; }
      aside[epub|type~="footnote"] { display: none; }
      [align="left"] { text-align: left; } [align="right"] { text-align: right; } [align="center"] { text-align: center; } [align="justify"] { text-align: justify; }
      :is(hgroup, header) p { text-align: unset; hyphens: unset; }
      h1, h2, h3, h4, h5, h6, hgroup, th { text-wrap: balance; }
      pre { white-space: pre-wrap !important; tab-size: 2; }
      p, li, blockquote, dd { line-height: 1.5; text-align: justify !important; hyphens: auto; }`);
  }
  let shown;
  view.renderer.addEventListener('relocate', ({ detail }) => { shown = detail; });
  const sizes = view.book.sections.map((section) => (section.linear !== 'no' && section.size > 0 ? section.size : 0));
  const total = sizes.reduce((a, b) => a + b, 0);
  /** What the texts are written down with: enough to tell a place by, and how much is looked through for it, blanks included. */
  const SHOWN = 40;
  const FAR = 4000;
  // As Passages.isVisible: no blanks, characters that show nothing, or pictures.
  const seen = /[^\s\p{Z}\p{Cf}\uFEFF\uFFFC]/u;

  /** Without what isn't shown at all: scripts, styles, and what a stylesheet hides. */
  const texts = (doc) => {
    const walker = doc.createTreeWalker(doc.body ?? doc.documentElement, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_CDATA_SECTION);
    const nodes = [];
    while (walker.nextNode()) {
      if (walker.currentNode.parentElement.checkVisibility({ visibilityProperty: true })) {
        nodes.push(walker.currentNode);
      }
    }
    return nodes;
  };
  const visible = (text) => [...text].filter((c) => seen.test(c)).join('');
  /** The visible text before where a range starts and from there on. */
  const around = (doc, range) => {
    let before = '';
    let after = '';
    for (const node of texts(doc)) {
      if (node === range.startContainer) {
        before += node.data.slice(0, range.startOffset);
        after += node.data.slice(range.startOffset);
      } else if (range.comparePoint(node, 0) < 0) {
        before += node.data;
      } else {
        after += node.data;
      }
    }
    return { before: visible(before.slice(-FAR)).slice(-SHOWN), after: visible(after.slice(0, FAR)).slice(0, SHOWN) };
  };
  /** Whether a text of at most SHOWN characters has another one in it but for a few more in between: what Moon+ hides, such as the number of a page. */
  const hasInOrder = (text, wanted) => {
    let found = 0;
    let more = 0;
    for (const c of text) {
      if (found < wanted.length) {
        c === wanted[found] ? found++ : more++;
      }
    }
    return more <= SHOWN / 2 && (found === wanted.length || text.length === SHOWN);
  };
  /** How much of the file's text comes before where a range starts, with what a stylesheet hides, but without scripts and styles. */
  const shareBefore = (doc, range) => {
    const walker = doc.createTreeWalker(doc.body ?? doc.documentElement, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_CDATA_SECTION);
    let before = 0;
    let all = 0;
    while (walker.nextNode()) {
      const node = walker.currentNode;
      if (!node.parentElement.closest('script, style')) {
        all += node.data.length;
        before += node === range.startContainer ? range.startOffset : range.comparePoint(node, 0) < 0 ? node.data.length : 0;
      }
    }
    return all === 0 ? 0 : before / all;
  };
  /** The pictures that come from where a range starts on, before any text. */
  const picturesAtStart = (doc, range) => {
    const text = texts(doc).find((node) => seen.test(node === range.startContainer ? node.data.slice(range.startOffset) : node.data)
      && (node === range.startContainer || range.comparePoint(node, 0) >= 0));
    return [...doc.querySelectorAll('img, svg, video, image')].filter((picture) => {
      const index = [...picture.parentNode.childNodes].indexOf(picture);
      return picture.checkVisibility({ visibilityProperty: true }) && range.comparePoint(picture.parentNode, index) >= 0
        && (!text || picture.compareDocumentPosition(text) & Node.DOCUMENT_POSITION_FOLLOWING);
    });
  };
  /** A book with a fixed layout doesn't say which of two pages is which file. */
  const documentOf = async (index) => {
    const contents = view.renderer.getContents();
    const source = view.isFixedLayout ? await view.book.sections[index].load() : null;
    return contents.find((content) => content.index === index || source && content.doc?.URL === source)?.doc;
  };
  /** A passage on the page, as someone would select it. */
  const select = (doc, index, page) => {
    const places = texts(doc).flatMap((node) => Array.from({ length: node.data.length }, (_, i) => [node, i, node.data[i]])
      .filter(([, i, c]) => seen.test(c) && !/\p{Cs}/u.test(c) && page.comparePoint(node, i) === 0)); // not in the middle of a character
    if (places.length < 2) {
      return null;
    }
    const from = Math.floor(random() * (places.length - 1));
    const length = 1 + Math.floor(random() * (random() < 0.5 ? 60 : 800));
    const range = doc.createRange();
    range.setStart(places[from][0], places[from][1]);
    const [last, at] = places[Math.min(places.length - 1, from + length)];
    range.setEnd(last, at + 1);
    return { cfi: view.getCFI(index, range), text: range.toString().trim() };
  };

  const pages = [];
  let notShown = 0;
  for (let i = 0; i < count; i++) {
    shown = null;
    await view.goToFraction(random());
    if (random() < 0.5) {
      await view.next();
    }
    if (!shown) {
      notShown++; // the last page, from which there is no next one
      continue;
    }
    const { index, range, fraction = 0, size = 1 } = shown;
    const doc = await documentOf(index);
    const start = range ?? doc.createRange();
    if (!range) {
      start.selectNodeContents(doc.body ?? doc.documentElement);
    }
    const pictures = picturesAtStart(doc, start);
    const partsBefore = sizes.slice(0, index).reduce((a, b) => a + b, 0);
    pages.push({
      cfi: view.lastLocation.cfi,
      section: index,
      // How much of the book comes before the page, and before its end.
      from: (partsBefore + fraction * sizes[index]) / total,
      to: (partsBefore + (fraction + size) * sizes[index]) / total,
      sectionFrom: partsBefore / total,
      sectionTo: (partsBefore + sizes[index]) / total,
      share: shareBefore(doc, start),
      ...around(doc, start), // empty when there are only pictures
      pictures: pictures.filter((picture) => /^(img|image)$/i.test(picture.localName)).map((picture) => [...doc.querySelectorAll('img, image')].indexOf(picture)),
      selection: select(doc, index, start),
    });
  }

  const wrong = [];
  const off = [];
  const isOff = (place, problem) => (place.exact ? wrong : off).push({ ...place, problem });
  for (const place of places) {
    await view.goTo(place.cfi);
    const { index, anchor } = view.resolveNavigation(place.cfi);
    const doc = await documentOf(index);
    const found = doc && anchor(doc);
    if (!found?.startContainer) {
      isOff(place, 'leads nowhere');
    } else if (place.picture !== undefined) {
      const { startContainer, startOffset } = found;
      const picture = [...doc.querySelectorAll('img, image')][place.picture];
      if (!picture || startContainer !== picture && startContainer.childNodes[startOffset] !== picture) {
        isOff(place, 'is not at the picture');
      } else if (shown.range && !shown.range.intersectsNode(picture)) {
        isOff(place, 'is not on the page that opens');
      }
    } else if (place.text === undefined) {
      const { before, after } = around(doc, found);
      // Moon+ can have less, as a part of its chapter can end anywhere. But not where the file ends, and not at the place itself. As Passages does it.
      const sameAfter = place.endsFile ? after === place.after : after.startsWith(place.after) && (after === '' || place.after !== '');
      const sameBefore = place.startsFile ? before === place.before : before.endsWith(place.before);
      const isSame = sameAfter && sameBefore
        || place.withoutHidden && hasInOrder(after, place.after) && hasInOrder([...before].reverse().join(''), [...place.before].reverse().join(''));
      if (!isSame || place.before + place.after === '') {
        isOff(place, `is at "${after}"`);
      } else if (shown.range && shown.range.comparePoint(found.startContainer, found.startOffset) !== 0) {
        isOff(place, 'is not on the page that opens');
      }
    } else if (visible(found.toString()) !== place.text) {
      isOff(place, `covers "${found.toString()}"`);
    }
  }
  return { pages, notShown, opened: places.length, wrong, off };
}

const server = await serve(foliate, books);
const browser = await chromium.launch();
const todo = booksIn(books);
const problems = [];
let done = 0;
let pagesDone = 0;
let opened = 0;
let notShown = 0;
const uncertain = [];
async function work() {
  for (let name = todo.shift(); name; name = todo.shift()) {
    const number = [...name].reduce((hash, c) => (Math.imul(hash, 31) + c.codePointAt(0)) | 0, Number(seed));
    const page = await browser.newPage({ viewport: WINDOWS[Math.abs(number) % WINDOWS.length] });
    const placesFile = join(out, `${name}.places.json`);
    const pagesFile = join(out, `${name}.pages.json`);
    rmSync(pagesFile, { force: true }); // of an earlier run, in case this one fails
    try {
      await page.goto(server.url);
      const places = existsSync(placesFile) ? JSON.parse(readFileSync(placesFile, 'utf8')) : [];
      const result = await Promise.race([
        page.evaluate(readBook, { name, count: Number(count), seed: number, places }),
        new Promise((_, reject) => { setTimeout(() => reject(new Error('takes too long')), TOO_LONG).unref(); }),
      ]);
      writeFileSync(pagesFile, `[\n${result.pages.map((each) => JSON.stringify(each)).join(',\n')}\n]\n`);
      pagesDone += result.pages.length;
      notShown += result.notShown;
      opened += result.opened;
      uncertain.push(...result.off.map((each) => `uncertain: ${name}: ${each.cfi} ${each.problem}`));
      problems.push(...result.wrong.map((each) => `${name}: ${each.cfi} ${each.problem}, not ${each.picture === undefined ? `"${(each.text ?? each.after).slice(0, 80)}"` : `at picture ${each.picture}`}`));
    } catch (error) {
      problems.push(`${name}: ${String(error).split('\n')[0]}`);
    } finally {
      await page.close();
    }
    done++;
  }
}
await Promise.all(Array.from({ length: AT_ONCE }, work));
await browser.close();
server.close();
[...uncertain.sort(), ...problems.sort()].forEach((problem) => console.log(problem));
console.log(`${done} books, ${pagesDone} pages written (${notShown} fewer, as the reader showed no other), ${opened} places opened, ${problems.length} problems, ${uncertain.length} off that Java wasn't certain of`);
process.exitCode = problems.length > 0 || done === 0 ? 1 : 0;
