// Comparison `mobi6-chapters`: where readsync's CFIs for places in a MOBI6 book lead. readsync's own bridge makes the CFI
// (generateMobiCfi), and its copy of the reader's code finds the place again. Reads the places (`filepos`) as a JSON array
// from stdin and writes one object for each to stdout:
//
// - `section`: the number of the section;
// - `text`: the first 30 characters from the CFI's place to the section's end that aren't blank;
// - `atPlace`: the same from the place itself, which the CFI can miss: readsync gives the start of the element that the
//   place is in. null where readsync can't find the place and gives the section's start: without an anchor, which the
//   reader only makes for places that the book's text links to.
//
// Of a book in both formats it writes {"error": ...}: the reader's code opens the KF8 half, which has no such places.
//
//   node mobi6_chapters.mjs <book>

import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const TEXT_LENGTH = 30;

const lib = join(process.env.READSYNC_CFI_BRIDGE, 'lib');
const { generateMobiCfi } = createRequire(import.meta.url)(join(lib, 'mobi_cfi.js')); // also sets up jsdom as the browser
const foliate = (name) => import(pathToFileURL(join(lib, 'vendor', 'foliate', name)));
const [{ MOBI }, CFI] = [await foliate('mobi.js'), await foliate('epubcfi.js')];

const bytes = readFileSync(process.argv[2]);
const book = await new MOBI({ unzlib: (data) => data }).open(new Blob([bytes]));

function textFrom(range, body) {
  const rest = range.cloneRange();
  // To the end of the section.
  rest.setEnd(body, body.childNodes.length);
  return rest.toString().replace(/\s+/g, '').slice(0, TEXT_LENGTH);
}

async function follow(filepos) {
  const cfi = await generateMobiCfi(bytes.toString('base64'), filepos);
  const parts = CFI.parse(cfi);
  const section = CFI.fake.toIndex((parts.parent ?? parts).shift());
  const document = await book.sections[section].createDocument();
  // Written as in readsync's bridge.
  const { anchor } = book.resolveHref(`filepos:${String(filepos).padStart(10, '0')}`);
  const place = document.createRange();
  if (anchor(document)) {
    place.setStartAfter(anchor(document));
  }
  return {
    section,
    text: textFrom(CFI.toRange(document, parts), document.body),
    atPlace: anchor(document) ? textFrom(place, document.body) : null,
  };
}

let out = { error: `readsync opens this book as ${book.constructor.name}` };
if (book.constructor.name === 'MOBI6') {
  out = [];
  for (const filepos of JSON.parse(readFileSync(0, 'utf-8'))) {
    out.push(await follow(filepos));
  }
}
process.stdout.write(JSON.stringify(out));
