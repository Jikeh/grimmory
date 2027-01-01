# Moon+ differential harness

Runs **readsync** (called the reference here) and Grimmory's **Java Moon+ position library** on the same inputs and fails on
any difference. Test-only: nothing here ships in Grimmory's image. One comparison, `mobi-sections`, has Grimmory's own
reader as its reference instead.

readsync wasn't reliable itself: a difference says that the two disagree, not that Java is wrong. What decides is Moon+ on the phone, its decompiled code, or
Grimmory's reader in Chromium. Don't change Java code only to match readsync.

```
just harness run            # build the reference image, write readsync's outputs, compare the Java side
just harness run --save     # same, and save every difference as a Java regression case
```

Exit code is non-zero on any difference. The report is `tools/moon-harness/out/report.md` (and `report.json`):
a summary per comparison, the known differences that were skipped and why, and for every differing input
the differing fields plus the input and both full outputs.

## How it works

1. **Reference image** (`reference/Dockerfile`, `just harness build`): built from readsync's *source tree*,
   not its runtime image, with its dev dependencies (`uv sync --frozen`) and the Node CFI bridge
   (`npm ci`). The readsync revision (short commit, `-dirty` if the tree has changes) is recorded in
   every output. The harness adapter (`reference/harness/`, Python package `harness`) is copied in beside it.
2. **Reference outputs** (`just harness reference`): the adapter finds each comparison's inputs, calls
   readsync's functions directly and writes `out/reference/<comparison>.json`: per case an `id`, the `input`
   and readsync's `output` as JSON. Book content goes through `FakeGrimmoryClient`, which answers readsync's
   `download_book` call from the corpus (book id = path under the corpus), so readsync's own
   `EpubContentCache`/`MobiContentCache` and `CfiBridge` run unchanged (`ReadsyncEnv`).
3. **Java side** (`just harness java [--save]`): in the JDK 25 image from `dev.docker-compose.yml`,
   `MoonDifferentialHarnessTest` (skipped unless `MOON_HARNESS_DIR` is set) runs every case through the Java
   comparison of the same name, compares the two outputs and writes the report.

Outputs are compared structurally (`JsonDiff`): same keys, same array order, numbers by value; two failures are
equal whatever their messages say. `.an` content is compared as decompressed text, never as zlib bytes.

## Inputs

| Folder | Mounted at | Default | Override |
|---|---|---|---|
| readsync source tree | build context | `../readsync` next to this repo | `MOON_HARNESS_READSYNC` |
| samples (`.po`, `.an`, device fixtures) | `/samples` (read-only) | `backend/src/test/resources/moonsync` | `MOON_HARNESS_SAMPLES` |
| corpus (EPUB/MOBI/PDF books) | `/corpus` (read-only) | `backend/src/test/resources/moonsync/books` (Ulysses, Alice AZW, `edge-cases*`) | `MOON_HARNESS_CORPUS` |
| Grimmory's reader (foliate) | `/foliate` (read-only) | `frontend/src/assets/foliate` | – |
| output | `/out` | `tools/moon-harness/out` (git-ignored) | `MOON_HARNESS_OUT` |

Point the corpus at your library (or a subset folder) for a full run, e.g.
`MOON_HARNESS_CORPUS=/path/to/books just harness run`. `edge-cases.epub` is synthetic (original content, built by
`edge-cases/make_epub.py`): one spine file per family of HTML constructs where jsoup and parse5 are most likely to
build different trees (self-closing non-void tags, implied and misnested tags, tables, raw-text elements, SVG/MathML
and CDATA, entities, a BOM and text after `</body>`, a file without `<html>`, CRLF), plus the NCX shapes the chapter
map has to survive (nested navPoints, percent-encoded and non-ASCII hrefs, a missing file, an unresolvable anchor, a
missing or non-numeric `playOrder`, several chapters in one file, a file Moon+ splits). Rebuild it with
`python tools/moon-harness/edge-cases/make_epub.py` (deterministic). `edge-cases-mobi6.mobi` and `edge-cases-kf8.azw3`,
built by `edge-cases/make_mobi.py`, are the same for the MOBI family: Huffman compression, Windows-1252, links into the
middle of a tag, empty sections, KF8 fragments inside each other, a file that isn't well-formed, SVG drawings.
`edge-cases-mobi6-valid.mobi` is the first of them without a byte that is no character, which keeps Java from giving
positions, and without compression. Samples are every `*.po` and `*.an` file under the
samples folder plus the captures in device fixtures (`device/*.json`, ticket 00b): `po` captures, `probe`
captures (one highlight record, with the file's header recorded beside it) and `deleted` captures.

Other commands: `just harness selftest` (the fake client and the Node bridge against the corpus),
`just harness test-reference` (the adapter's own pytest suite, in the reference image),
`just harness reference --only <name>` (one comparison; the others show as "not run" in the report). In a full
reference run, a comparison with a Java side but no readsync output (registered on one side only) fails the run,
and so does a comparison with no cases (e.g. a samples override holding no matching files).

## Comparisons

| Name | readsync | Java | Compared |
|---|---|---|---|
| `po-roundtrip` | `po_parser.parse_po`, `serialize_po`, `with_percent` | `MoonPosition` | parsed fields; serialization of the parsed fields (percent re-formatted to one decimal); percent-only rewrites at fixed probe percents (rounding) |
| `an-roundtrip` | `an_parser.parse_an_epub_header`, `parse_an_epub`, `serialize_an_epub` | `MoonAnnotationFile` | header; every record's fields; the records and header read back after each side's writer lays the whole file out afresh (Java: `MoonAnnotationFile.of`, Moon+'s 16-line layout) |
| `epub-structure` | `EpubContentCache` | `EpubPackage` | per corpus EPUB: spine hrefs and paths, which spine items are readable, NCX navPoints (`playOrder`, href, fragment), the trust gate, each navPoint's spine index |
| `epub-parser-parity` | `new JSDOM(html)` (the bridge's parser) and `walk.js`, via `reference/harness/tree_signature.js` | `MoonHtml` (jsoup, normalized) and `ChapterText` | per spine file: a digest of the element and text-node sequence (`tree_signature.js` defines it), element and text-node counts, the walk's text length and digest |
| `epub-chapter-map` | `EpubNcxCache` | `MoonChapterMap` | every chapter index, with and without the single-chunk guard; reverse lookups at 0 and around each anchor |
| `epub-moon-render` | the bridge's `describeMoonSplitMap`, `renderMoonChunk`, `mapSourceOffsetToMoonOffset`, `mapMoonOffsetToSourceOffset` | `MoonSplit.readsyncSplitMap`, `MoonRender` with `Rules.READSYNC` | per spine file: the split map (raw and plain chunk bounds, part labels); per chunk, in four render modes (trimming on/off × indent on/off): the rendered text's length and digest, sampled plain → rendered and rendered → plain offsets |
| `epub-cfi` | the bridge's `generatePointCfi`, `generateRangeCfi`, `resolveCfi` (`lib/cfi.js`), via `reference/harness/cfi_samples.js` | `ChapterCfi`, `EpubCfi` | per spine file, at sampled offsets: the CFI of each and of each range between two neighbours, and the offsets each side reads its own CFIs back as |
| `epub-po-push` | `adapt_progress_diff_for_write` (its exact reverse path) through the Grimmory connector | `MoonCfiConverter.startInMoon`, `MoonPosition` | per spine file, at its ends and sixths: the `.po` written for a page of Grimmory's reader; readsync's for the page that ends there, Java's for the page that starts there, which is the same character |
| `epub-highlights` | `resolve_grimmory_cfi_to_moon_coordinates`, `resolve_moon_coordinates_to_grimmory_cfi` through the Grimmory connector | `MoonCfiConverter.toSelection` | per spine file, at its twelfths: a passage of 60 characters, brought to Moon+'s coordinates by each side itself, and the CFI range each side gives the highlight there. Notes have no part in it |
| `epub-an-push` | the highlight records that `interops/moon_grimmory_annotations.py` makes of Grimmory's annotations, written by the Moon+ connector | `MoonHighlightSending`, `MoonAnnotationFile` | per EPUB: the `.an` each side makes of the same highlights in Grimmory (the passages of `epub-highlights`), added to the same file of Moon+'s: which are in it, where, how long, in which color, and that Moon+'s own records stay. Neither the text, which readsync takes from Grimmory, nor the style and the note, which it doesn't sync |
| `pdf-po-push` | `GrimmoryConnector.write_progress`, `adapt_progress_diff_for_write` | `PdfPlaces`, `MoonPosition` | Moon+'s position in a PDF, brought to Grimmory and sent back: every one that a phone wrote (`device/cs-for-dummies-pdf.json`), and the ends and sixths of made-up PDFs; the page and percentage of the `.po` that is sent |
| `mobi-sections` | none: Grimmory's own copy of foliate (`mobi.js`) in Node, via `reference/harness/foliate_mobi.mjs` | `MobiBook` | per section of each `.mobi`, `.azw` and `.azw3`: size, decoded text, how the reader parses it, a digest of the resulting tree |
| `mobi6-chapters` | `moon_mobi_util.mobi6_chapter_fileposes` and the bridge's `generateMobiCfi`, followed to its text by `reference/harness/mobi6_chapters.mjs` | `SyncedMobi`, `MoonCfiConverter` | per MOBI6 book: the chapters' places in the book's text (`filepos`), in the order of their numbers; for up to 12 chapters, the section and the text that the CFI of the chapter's start leads to |

`epub-cfi` compares both on the tree readsync uses, an HTML parser's. Grimmory's reader parses most files as XML, so
production counts in that tree instead (`ReaderText`); it is checked against the reader's own CFIs
(`ReaderCaptureTest`, captures from `tools/reader-cfi`), and the whole way from a Moon+ position to a CFI and back
against the device fixtures (`MoonCfiConverterDeviceTest`).

`epub-moon-render` checks the port of readsync's renderer, which shares only its line breaks and text buffer with the
rules production uses: no differences here says little about real offsets. Production positions use Moon+'s own rules
(`MoonRender.Rules.MOON`: block elements, tables, lists, images, Moon+'s chunking), where readsync is known to be
off; those are proven against the device fixtures instead (`MoonChapterTextDeviceTest`), not against readsync.

`mobi-sections` runs the reader's decoder with jsdom as the browser. The reader's CFIs in a real browser are checked by
`MobiReaderCaptureTest` (captures from `tools/reader-cfi`).

`mobi6-chapters` only covers what readsync gets right: starts of chapters in books that are MOBI6 only. Everything else about
MOBI positions is checked by `MoonCfiConverterDeviceTest` (positions from a phone), `MobiRoundTripTest`, and `LibmobiFilesTest`
(the files Moon+'s library makes).

**Diagnosing a parser-parity difference**: the digest only says *that* the trees differ. Print both event sequences for
the spine file and diff them: on the Java side `TreeSignature.events(MoonHtml.parse(html))`, on the
reference side `tree_signature.js` with `TREE_EVENTS=1` (plain `node`, `READSYNC_CFI_BRIDGE` pointing at readsync's
`cfi_bridge` folder, a JSON array of HTML strings on stdin). Fix the difference in `MoonHtml` (each normalization there
names the WHATWG rule jsoup departs from), add the construct to `edge-cases/make_epub.py`, and pin it in `MoonHtmlTest`.

## Known differences (exempt from parity)

Deliberate deviations (spec, "Where this deliberately differs from readsync") and readsync errors found on the
device are never "fixed" to match readsync. The comparison declares them and the report counts them:

- **Note text** (ticket 02): readsync has no bookmark or note field and folds both slots into `text`. Java's
  `bookmark`/`note` are reported but not compared on their own; Java's `text` is compared folded the same way
  (`AnRoundTripComparison.readsyncText`), so the highlighted text is still checked on records with a note.
- **PDF `.an` files**: the class compared here, `MoonAnnotationFile`, rejects them, as `MoonPdfAnnotationFile` reads them (readsync parses them in the same place); readsync also takes `#A*#` anywhere in the
  file as PDF, Grimmory only on line 0 (exempt only when line 0 has no tag). Whole case exempt.
- **Header-less `.an` files** (only deleted-notes records) and **lone `#` columns**: Grimmory parses them,
  readsync can't. Whole case exempt.
- **Negative `.po` scroll suffix**: Grimmory accepts it, readsync takes digits only. Whole case exempt.
- **Spine files with a percent-encoded or `../` href**: readsync looks for the href as it is written and can't read
  them; Java resolves it, as Grimmory's reader does. A book with one is exempt from the EPUB comparisons.
- **CFIs with an id several elements have**: readsync's CFI library goes to the first of them, whatever the step's
  number, so it reads its own CFIs back as another place. Java takes the element at the step's number. It also
  miscounts in a text that the tree has in two pieces (character references moved out of a table). Only offsets read
  back are exempt, and only where Java's is right: for a range, the one the CFI was made for; for a point (duplicate ids
  only), neither before it nor after the next sample's.
- **CFIs with a `=` in an id**: Java escapes it, as Grimmory's reader does; readsync doesn't. Not exempt, as no book has
  one: it would be reported.
- **A point in the blank at the end of a file**: Java goes back to the last character shown. Grimmory's reader finds
  nothing to scroll to in readsync's CFI and opens the file at its start. Exempt from the last character on, in files
  that end in a blank, if Java's CFI leads right behind that character.
- **Not sampled, because readsync never makes them** (`ChapterCfiTest` and `EpubCfiTest` cover them): a step to an element without an
  offset, which Grimmory's reader writes, is the first text in or after it (readsync: the start or end of the file); an
  offset past the end of a text, or a step to nothing, is unresolvable (readsync: some place before it, or an error); a
  range with an empty part (`/4/2,,/2/1:16`) is read (readsync fails); a CFI that only names a file (`epubcfi(/6/8)`, as
  Grimmory's reader has it in a book with a fixed layout) is its start.
- **Which end of the page is pushed** (spec): readsync sends the phone to the page's end, Grimmory to its top. `epub-po-push`
  gives readsync the page before, so both name the same character.
- **Offsets pushed to Moon+** (`epub-po-push`): Moon+'s offsets count the text Moon+ shows, with its own line breaks and
  the text of scripts, which readsync doesn't know. The numbers are exempt only where Moon+ shows at Java's place the
  text that the page starts with (20 characters after it or before it), in the same chapter and chunk as readsync's. A page that
  starts with the blank between two chapters is at the start of the second one in Java, and at the end of the first in readsync. Where
  the texts differ, they are exempt only if Java itself calls the place inexact, or if Moon+ has no text there (a page
  with only a picture, a heading that a stylesheet hides).
- **Pages readsync has no exact place for** (`epub-po-push`): it writes a percentage alone, for example in files that Moon+
  cuts into several chunks and in chapters made of several files. Java's place is checked against the text there as well. The
  other way round, Java pushes nothing for text that Moon+ doesn't show, or that it can't find in a file with a CDATA section.
- **Highlights** (`epub-highlights`): a CFI that differs is only exempt where Java's covers exactly the text of the passage, blanks aside.
  The same text can have several CFIs: Java ends one in the paragraph that has the last character, as Grimmory's reader does, readsync in the blank
  after it. readsync has none for files that Moon+ cuts into several chunks or that several chapters start in, and one that covers another text for some.
  Java's may only be missing or cover another text where Moon+ doesn't show the passage or shows something in between (a script), where it goes over two chunks,
  in a file with a CDATA section, or where Java itself calls the place inexact: a sync then goes by the text of the highlight (`MoonHighlightFinder`).
- **Highlights sent to Moon+** (`epub-an-push`): only the four numbers of the place (chapter, part, offset, length) are exempt, and only where
  Moon+ shows exactly the passage at Java's; as with `epub-po-push`, readsync doesn't know Moon+'s line breaks. What
  Moon+ hides may be missing, as the brackets around ruby text. A highlight that only one side
  sends is exempt where Moon+ shows the passage at Java's place, or where Java has one of the reasons above for having none.
- **The page of a PDF in Grimmory** (`pdf-po-push`): readsync gives Grimmory Moon+'s number as it is. Moon+ counts from 0 and
  Grimmory from 1, so Grimmory opens the page before. Only that page is exempt, and only when it is one less than Java's.
  For a page that was read in Grimmory, readsync likewise writes a number one too high. `pdf-po-push` doesn't compare that, as it only
  sends back pages that came from Moon+; `MoonPdfDatabaseTest` checks Java's.
- **MOBI chapter numbers**: readsync's `resolve_mobi_chapter_filepos` is off by one where front matter precedes the first
  NCX entry, and `mobi6_chapter_fileposes` uses INDX record order instead of the NCX tree in document order
  (`docs/moon-sync/moon-format-reference.md`, "Differences from readsync's notes"). The order of the chapters is exempt
  where both sides have the same ones; the device fixtures (`device/alice-mobi.json`, `device/alice-azw.json`) prove Java's.
- **Where a MOBI chapter starts in its section**: readsync gives the start of the element that holds the place, or of the
  section when Grimmory's reader has no anchor there. The text is only exempt if Java's is the one behind the reader's
  anchor, or if there is no anchor. The section is always compared.
- **Not compared: positions behind a MOBI chapter's start.** readsync adds the offset, which counts Moon+'s characters, to a
  place in bytes (`resolve_mobi_chapter_filepos`), so its result is known to be off [device: `alice-mobi.json`].
- **MOBI books with bytes that are no characters**: Java gives no positions (`docs/moon-sync/mobi-decoding.md`). Whole case
  exempt from `mobi6-chapters`; a book that Java refuses for any other reason is reported.
- **MOBI books that Java refuses** (`docs/moon-sync/mobi-decoding.md`, "Known gaps": DRM, a KF8 text of the
  wrong length, books made to exhaust memory): the reader's decoder gives something for them. Not exempt, as no
  book at hand is one: it would be reported.

## Adding a comparison

1. **Reference side**: a module in `reference/harness/` with `NAME`, `cases(roots)` (yield `Case(id, input)`;
   inputs are JSON: `{"file": "samples/…"}` / `{"file": "corpus/…"}` or `{"text": …}`, plus any keys you need)
   and `run(input, roots)` (readsync's output as JSON; failures as `{"error": "…"}`). Use `ReadsyncEnv` for book
   content and the bridge. List it in `COMPARISONS` in `reference/harness/__init__.py` and add a test in
   `reference/tests/`.
2. **Java side**: a `HarnessComparison` (for whole EPUBs, an `EpubHarnessComparison`) in `backend/src/test/java/org/booklore/service/moonsync/harness/` with
   the same name, whose `run` gives the same JSON shape from the Java library. Declare known differences with
   `exemption` (whole case) or `ignoredFields` (JSON pointers), each with its reason. List it in
   `MoonDifferentialHarness.COMPARISONS` and add a unit test.
3. `just harness run`, then document the comparison in the table above.

## Regression cases

`just harness run --save` writes each differing case to
`backend/src/test/resources/moonsync/harness/regressions/<comparison>/<slug>.json` (input, readsync's output as
`expected`, readsync revision), copying an input file beside it. `MoonHarnessRegressionTest` runs those cases in
the normal test suite, without readsync or Docker, so each one fails until the Java side is fixed. If a case turns
out to be a deliberate deviation, declare it in the comparison and delete the case. Corpus inputs can be books
that aren't free to redistribute: check before committing one.
