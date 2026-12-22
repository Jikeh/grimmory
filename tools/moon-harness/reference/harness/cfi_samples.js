'use strict';

// CFIs at sampled offsets of each spine file, for comparison `epub-cfi`: readsync's own `lib/cfi.js` on the tree it
// uses (`new JSDOM(html)`), run here directly because the bridge would parse the file again for every CFI. Reads a JSON
// array of HTML strings (or null) on stdin, writes a JSON array of
//
//   { length, shownLength, duplicateIds, points: [[offset, cfi, resolved]], ranges: [[start, end, cfi, resolvedStart, resolvedEnd]] }
//
// `length` is the walk's text length, `shownLength` that without the blank at its end, and `duplicateIds` the ids several
// elements have, sorted; points are taken at the sampled offsets, ranges between each two neighbouring ones. A CFI readsync can't make, and what it can't resolve, is null. The Java side (EpubCfiComparison) takes the same
// samples (`samples`, the rule of epub_moon_render.py).

const path = require('path');

const bridge = process.env.READSYNC_CFI_BRIDGE;
const { JSDOM } = require(path.join(bridge, 'node_modules', 'jsdom'));
const { walkChapterText } = require(path.join(bridge, 'lib', 'walk'));
const { generatePointCfi, generateRangeCfi, resolveCfi } = require(path.join(bridge, 'lib', 'cfi'));

const SAMPLES = 16;

function samples(length) {
  const picked = new Set([0, 1, length - 1, length, length + 5]);
  for (let i = 1; i < SAMPLES; i++) {
    picked.add(Math.floor((i * length) / SAMPLES));
  }
  return [...picked].filter((offset) => offset >= 0).sort((a, b) => a - b);
}

function orNull(call) {
  try {
    return call();
  } catch {
    return null;
  }
}

function sampled(html, spine) {
  const { body } = new JSDOM(html).window.document;
  const text = walkChapterText(body).map(({ node }) => node.data).join('');
  const { length } = text;
  const offsets = samples(length);
  const ids = Array.from(body.ownerDocument.querySelectorAll('[id]'), (element) => element.id).filter((id) => id);
  return {
    length,
    shownLength: text.trimEnd().length,
    duplicateIds: [...new Set(ids.filter((id, i) => ids.indexOf(id) !== i))].sort(),
    points: offsets.map((offset) => {
      const cfi = orNull(() => generatePointCfi(body, spine, offset));
      return [offset, cfi, orNull(() => resolveCfi(body, cfi).offset)];
    }),
    ranges: offsets.slice(1).map((end, i) => {
      const cfi = orNull(() => generateRangeCfi(body, spine, offsets[i], end));
      const resolved = orNull(() => resolveCfi(body, cfi));
      return [offsets[i], end, cfi, resolved ? resolved.startOffset : null, resolved ? resolved.endOffset : null];
    }),
  };
}

let input = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => { input += chunk; });
process.stdin.on('end', () => {
  const htmls = JSON.parse(input);
  process.stdout.write(JSON.stringify(htmls.map((html, spine) => (html === null ? null : sampled(html, spine)))));
});
