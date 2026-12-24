// Comparison `mobi-sections`: what Grimmory's reader makes of a MOBI-family book. Runs the reader's own decoder
// (frontend/src/assets/foliate/mobi.js, mounted at GRIMMORY_FOLIATE) with jsdom as the browser, and writes one JSON
// object to stdout: `format`, and per section what the Java side (MobiSectionsComparison) computes the same way:
//
// - `size`: the section's size, which the reader counts its percentage in;
// - `html`: length and SHA-256 (of the UTF-16LE code units) of the decoded text, before it is parsed;
// - `type`: how the reader ends up parsing it, opening the sections in order;
// - `tree`: the tree the reader shows, as a signature (tree_signature.js). The reader parses the text, writes the
//   result out as XML and gives that to the browser, so this is the tree of what it wrote.
//
// A section without content, which the reader skips, is null; one it can't open is {"error": ...}.
//
//   node foliate_mobi.mjs <book>

import { resolveObjectURL } from 'node:buffer';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const require = createRequire(import.meta.url);
const { JSDOM } = require(join(process.env.READSYNC_CFI_BRIDGE, 'node_modules', 'jsdom'));
const { signature, events } = require('./tree_signature.js');

const { window } = new JSDOM('<!doctype html>');
globalThis.document = window.document;
globalThis.DOMParser = window.DOMParser;
globalThis.XMLSerializer = window.XMLSerializer;
// Only used for selectors of link targets, which nothing here looks up.
globalThis.CSS = { escape: String };
// The reader warns about resources it can't load; stdout is the result.
console.warn = () => {};

const { isMOBI, MOBI } = await import(pathToFileURL(join(process.env.GRIMMORY_FOLIATE, 'mobi.js')));

const digest = (text) => createHash('sha256').update(text, 'utf16le').digest('hex');
const failure = (e) => ({ error: `${e.name}: ${e.message}` });

async function section(book, { load, size }) {
  let html;
  const loadText = book.loadText;
  book.loadText = async (of) => { html = await loadText.call(book, of); return html; };
  try {
    const blob = resolveObjectURL(await load());
    const { document } = new JSDOM(await blob.text(), { contentType: blob.type }).window;
    if (book.constructor.name === 'MOBI6') {
      document.head.lastElementChild.remove(); // the reader's own stylesheet
    }
    return {
      size,
      html: { length: html.length, digest: digest(html) },
      type: blob.type,
      tree: process.env.TREE_EVENTS ? events(document) : signature(document),
      ...(process.env.TREE_EVENTS ? { source: html } : {}),
    };
  } catch (e) {
    return failure(e);
  } finally {
    book.loadText = loadText;
  }
}

async function sections(path) {
  const file = new Blob([readFileSync(path)]);
  if (!await isMOBI(file)) {
    throw new Error('not a MOBI book');
  }
  const book = await new MOBI({ unzlib: (data) => data }).open(file);
  const out = [];
  for (const each of book.sections) {
    out.push(each.load ? await section(book, each) : null);
  }
  return { format: book.constructor.name, sections: out };
}

process.stdout.write(JSON.stringify(await sections(process.argv[2]).catch(failure)));
