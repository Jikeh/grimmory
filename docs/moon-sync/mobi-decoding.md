# MOBI books: decoding, and exact positions (tickets 07 and 08)

**Go.** Java decodes MOBI6 and KF8 books (`.mobi`, `.azw`, `.azw3`) into exactly the sections Grimmory's reader has, on
every book we could find, and Moon+'s side of the conversion is what we already have for EPUBs, on the files that Moon+'s
MOBI library makes. `SyncedMobi.read(path)` gives both sides of a book, and `MoonCfiConverter` converts positions between
them as it does for EPUBs.

The decoder is `org.booklore.service.moonsync.position.mobi`: `MobiBook.read(path)` gives the format and the
`MobiSection`s, each with its text (`ChapterText`) and the start of its CFIs. It decodes the way the reader's `mobi.js`
(foliate) does, oddities included, because a CFI counts in the reader's tree.

## What was compared (2026-12-24)

| Against | Books | Result |
|---|---|---|
| foliate's own output in Node: decoded text, size, media type and tree of every section (harness, `mobi-sections`) | the 4 committed books, and 53 local ones (Alice AZW is in both) | no difference |
| the reader's own CFIs in Chromium: every text of every section that is exact (`MobiReaderCaptureTest`) | the same | no difference; all sections of real books are exact |
| the files libmobi, Moon+'s MOBI library, makes of the book: HTML, stylesheets, table of contents (`LibmobiFilesTest`) | the same | the same bytes, except the names of fonts in stylesheets |
| readsync: which section and text each chapter of a MOBI6 book starts at (harness, `mobi6-chapters`) | the same; readsync resolves 23 of them | the same sections; the same text wherever the reader has an anchor at the chapter's start. Numbers and places that readsync is known to have wrong aren't compared (the harness's README) |
| Moon+ positions all over the book as CFIs and back (`MobiRoundTripTest`) | the 53 local ones and the valid edge cases, 19,160 positions | each leads to its text and back to the same position, or with only blanks, pictures and Moon+'s own lines in between. For 95% the CFI says it is exact; the others are mostly behind tables that Moon+ pads. In the real books, the only positions without a CFI have no more text after them, or are in a chapter that is just the title Moon+ gives it |
| Moon+ on the phone: `alice-azw.json` and `alice-mobi.json` | both Alices | every probe, whose text was captured, is exactly at its offset, and so are the starts of chapters. Every position, these included, becomes a CFI and comes back (`MoonMobiDeviceTest`, `MoonCfiConverterDeviceTest`); the text at the other `.po` positions wasn't captured |

The local books are 21 conversions by Calibre (7 EPUBs as MOBI6, KF8 and joint), 28 of Project Gutenberg's own files (14
books in both formats) and 4 others. They aren't committed: not all are free. Tests take them from a folder
(`MOON_READER_CAPTURES`, `MOON_LIBMOBI_EPUBS`, `MOON_LOCAL_BOOKS`), and the harness from `MOON_HARNESS_CORPUS`.

Highlights go through the same conversion. All 9 that the phone made in both Alices get the very CFI that the reader's code gives the same words in Chromium, and go back to
the place that the phone has them at (`MoonCfiConverterDeviceTest`, 2026-12-31).

## Which half of a joint file Moon+ reads

**KF8**, like Grimmory's reader. A phone showed it on 2026-12-30 (Moon+ 11.0), with a joint file made for this: Ulysses by Calibre, in which two chapters had
other names in the MOBI6 half. Moon+'s chapter list had the names of the KF8 half. Moon+'s native loader (`libmloader.so`, the same file in 10.6 and 11.0) is the open-source
library libmobi. Its entry point (`Java_com_dozof_app_MLoader_load`) sets up libmobi with KF8 preferred, which is the
library's default, and never calls the function that switches to the MOBI6 half (`mobi_parse_kf7`). [disassembled]

The device fixture can't show it: in Alice AZW, both halves give the same text in all 15 chapters. In other joint files they
differ, often by the whole chapter list: in 6 of 8 others, libmobi finds only a single chapter in the MOBI6 half.

## How a position gets from one side to the other

- **Moon+'s side.** Moon+ has libmobi unpack the book into HTML files, stylesheets and an NCX, and goes on as with an EPUB.
  `LibmobiFiles` is a port of the parts of libmobi (0.12) that write these: links become `href="partNNNNN.html#…"`, pictures
  `resourceNNNNN.…`, and a MOBI6 book gets an anchor wherever a link or the table of contents leads. The EPUB code
  (`MoonChapterAssembly`, `MoonChapterText`) then gives the phone's offsets. `mobitool -e <book>` (Debian package
  `libmobi-tools`) writes the same files as an EPUB, to compare the port with.
- **The reader's side** is `MobiBook`, whose sections have other anchors in other places, and no page breaks.
- **What they share is the book's text.** Both sides remember which byte of it each piece of their HTML was copied from
  (`EditedBytes`), and `SyncedMobi` finds a place in one through these in the other. In a KF8 book, libmobi's file *i* is the
  reader's section *i*, with the ones it skips counted. In a MOBI6 book, libmobi has one file, which is cut where the
  reader's sections start.
- **Moon+'s EPUB loader does three things only for MOBI books** (10.8, `Epub.java`, `isMobi`) [decompiled]: it takes
  `<mbp:pagebreak/>`, written just so, out of chapters that it reads by their ids; it allows a book of 3 MB instead of 1 MB
  when it decides whether to read all chapters at once (it also needs fewer than 60 chapters, and ids in the table of
  contents); and it doesn't append a file of the front matter to a later chapter again.
- **A book with a single chapter**, EPUB or MOBI, is cut into the chapters that its own links lead to
  (`trySplitChapters`), if there are at least three of them [decompiled]. MOBI books without a table of contents have that.
- **Chapters** are the compiled NCX (`INDX` records) in the order of its tree, as libmobi writes it. Text before the first
  one is chapter 0.
- **The cover isn't in chapter 0.** On the phone, Alice AZW opened on its cover once, at offset 1. libmobi's text has no
  picture before chapter 1; it starts with a line break, so offset 1 is its first word. That is where Moon+ has it, too: a highlight there
  was at 1 [device: alice-azw `Z0`].

## Known gaps

None of the 53 books has any of these. A position is unresolvable in a section with one of the first ten
(`MobiBook.isExact`), or that the reader can't open or shows as a whole page (`MobiBook.hasPlaces`). A highlight in such a section is
left out both ways, also when its text would say where it is, and so are all in a book that is refused.

- **A KF8 file that isn't well-formed XML.** Once the reader has opened one, it takes everything it opens later as HTML
  as well, so the tree of the other sections depends on what was opened before. Those that are the same either way stay
  exact, up to 20,000 tags: larger ones aren't compared.
- **A section that says it is in another encoding than UTF-8**, in its XML declaration or in a `<meta>`, and isn't all
  ASCII. The reader passes it on in UTF-8, and the browser reads it in the encoding it names. EPUB files have the same
  problem, and `ReaderText.exact` now says so for them as well.
- **A character reference (`&…;`) that a browser doesn't know in XHTML.** As in EPUBs.
- **A drawing (SVG) that isn't well-formed**, of which the browser shows a part and an error message, or that has unknown
  character references or entities of its own.
- **A drawing that is a file of its own** (`kindle:embed`), not a part of the text. The reader puts it into the section as
  well, Java doesn't read it.
- **`<noscript>` in a section read as HTML.** The reader's frame allows scripts, so its browser takes the content as
  text, and Java takes it as elements. This also goes for EPUB files read as HTML.
- **A reference to a carriage return (`&#13;`) in a text**, next to other characters. The reader writes the parsed section out
  again with the character itself, and the browser then makes one line break of it and the one after it. The same goes for
  EPUBs. Where there is nothing to see between two elements, as converters leave them, it does no harm, except in HTML in
  the head or between the columns of a table: there Java's tree has other elements than the browser's, and it says so too.
- **More than 500 elements inside each other in a section read as HTML**, in EPUBs as well. A browser and jsoup both move
  what is deeper, but not from the same element on.
- **Two more things jsoup doesn't do as a browser does in HTML**, in EPUBs as well: it reopens only the last 12 formatting
  elements (`<b>`, `<font>`…) that a paragraph left open, and it doesn't know that a table stays in its paragraph after an
  old document type (HTML 4.0 Transitional and before, HTML 4.01 Transitional without the address of its definition).
  There may be others: on malformed HTML, the trees were compared for the books above, not in general.
- **The address of a resource in the text itself** (`kindle:flow:…`, `kindle:embed:…`, say in a manual about Kindle books).
  The reader replaces it there as well.
- **A KF8 book with a fixed layout** (EXTH 122, as comics and picture books have). The reader shows whole pages of it: its
  position is a section without a place in the text, and it doesn't go to such a place either.
- **A section the reader can't open**, because it refers to a picture or another part that the file doesn't have.
- **Bytes that are no characters** in the book's encoding. libmobi passes them on, and what Moon+ then shows isn't known, so no
  position in the same file of Moon+'s converts: in a MOBI6 book, that is the whole book.
- **A dictionary.** libmobi adds to its text; the book is refused.
- **A page break written with blanks** (`< PageBreak >`): Moon+ shows it as text, the reader takes it out. A position on it is
  unresolvable, one behind it isn't.
- **Contents with characters that XML doesn't allow** (control characters in a label, or an id cut in the middle of a
  character). libmobi writes them all the same. Whether Android's XML parser takes them isn't known, and Moon+ numbers the
  chapters by the files if not, so no position in the book converts.
- **A reference to half of a character pair** (`&#xD800;`): the paragraph it is in is unresolvable.
- **Books with DRM** are refused (`MobiContentException`). Grimmory's reader doesn't notice the encryption and shows
  gibberish.
- **Books made to exhaust memory or time** mostly are refused too: more than 32 MB of text, 500,000 tags in a section, 100,000
  sections, a large section that goes on after many `</body>`, more in an index or a dictionary than any real book has
  (`MobiBudget`), or records that overlap. That isn't a guarantee: HTML can also be made to give a large tree from little text, and the code for EPUBs has no limits at all.
- **A KF8 book whose text isn't as long as it says** is refused as a whole. Grimmory's reader still opens the sections before
  the first damaged part.
- **Huffman compression and Windows-1252** are only covered by synthetic books (`edge-cases-mobi6.mobi` and, without
  Huffman compression, `edge-cases-mobi6-valid.mobi`): no real one was at hand.
- **A joint file without a header where its KF8 half should start.** Grimmory's reader, and Java, fall back to the MOBI6
  half; what Moon+ does then is unknown. If the header is there but damaged, Java refuses the book, while the reader may
  open either half.

Reading a book takes 20 to 250 ms, up to 0.8 s for the largest (Shakespeare's complete works, 5.7 MB).
