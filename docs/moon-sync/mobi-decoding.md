# MOBI decoding: go or no-go for exact positions (ticket 07)

**Go.** Java decodes MOBI6 and KF8 books (`.mobi`, `.azw`, `.azw3`) into exactly the sections Grimmory's reader has, on
every book we could find, and Moon+'s side of the conversion turns out to be what we already have for EPUBs. Ticket 08
can start, as designed below.

The decoder is `org.booklore.service.moonsync.position.mobi`: `MobiBook.read(path)` gives the format and the
`MobiSection`s, each with its text (`ChapterText`) and the start of its CFIs. It decodes the way the reader's `mobi.js`
(foliate) does, oddities included, because a CFI counts in the reader's tree.

## What was compared (2026-12-24)

| Against | Books | Result |
|---|---|---|
| foliate's own output in Node: decoded text, size, media type and tree of every section (harness, `mobi-sections`) | the 3 committed books, and 53 local ones | no difference |
| the reader's own CFIs in Chromium: every text of every section (`MobiReaderCaptureTest`) | the same | no difference |
| the text libmobi, Moon+'s MOBI library, makes of the book | the 53 local ones | the same text; in KF8 books, blanks between elements can differ |
| Moon+ on the phone: every probe of `alice-azw.json` and `alice-mobi.json` | both Alices | every probe at exactly its captured offset |

The local books are 21 conversions by Calibre (7 EPUBs as MOBI6, KF8 and joint), 28 of Project Gutenberg's own files (14
books in both formats) and 4 others. They aren't committed: not all are free. The check of `alice-mobi.json` was therefore
done once, by hand; the one of `alice-azw.json` is a test.

## Which half of a joint file Moon+ reads

**KF8**, like Grimmory's reader. Moon+'s native loader (`libmloader.so`, the same file in 10.6 and 11.0) is the open-source
library libmobi. Its entry point (`Java_com_dozof_app_MLoader_load`) sets up libmobi with KF8 preferred, which is the
library's default, and never calls the function that switches to the MOBI6 half (`mobi_parse_kf7`). [disassembled]

The device fixture can't show it: in Alice AZW, both halves give the same text in all 15 chapters. In other joint files they
differ, often by the whole chapter list: in 6 of 8 others, libmobi finds only a single chapter in the MOBI6 half.

## What ticket 08 can build on

- **Moon+'s side.** Moon+ has libmobi unpack the book into HTML files and an NCX, and goes on as with an EPUB. With those
  files, the EPUB code (`MoonChapterAssembly`, `MoonChapterText`) gives the phone's offsets without any change
  (`MoonLibmobiDeviceTest`, on libmobi's output for Alice AZW). So Moon+'s position needs a port of the parts of libmobi
  that write the HTML and the NCX, not new offset rules. `mobitool -e <book>` (Debian package `libmobi-tools`) writes the
  same files as an EPUB, to compare the port with.
- **From one side to the other.** In a KF8 book, libmobi's file *i* is the reader's *i*-th section that isn't skipped. In a
  MOBI6 book, libmobi has one file, whose text is that of all sections one after the other.
- **Chapters** come from the book's compiled NCX (`INDX` records), which the decoder doesn't read yet: `MobiIndex` reads such
  records, but without their labels.

## Known gaps

None of the 53 books has any of these. For the first three, `MobiBook.isExact(section)` says so, and a position in such a
section should count as unresolvable.

- **A KF8 file that isn't well-formed XML.** Once the reader has opened one, it takes everything it opens later as HTML
  as well, so the tree of the other sections depends on what was opened before.
- **A section that says it is in another encoding than UTF-8.** The reader passes it on in UTF-8, and the browser reads
  it in the encoding it names.
- **A character reference (`&…;`) that a browser doesn't know in XHTML.** As in EPUBs.
- **`<noscript>` in a section read as HTML.** The reader's frame allows scripts, so its browser takes the content as
  text, and Java takes it as elements. This also goes for EPUB files read as HTML (ticket 06); no book has been seen with one.
  `isExact` doesn't notice it.
- **Books with DRM** are refused (`MobiContentException`). Grimmory's reader can't show them either.
- **Huffman compression and Windows-1252** are only covered by a synthetic book (`edge-cases-mobi6.mobi`): no real one
  was at hand.
- **A joint file whose KF8 half is damaged.** Grimmory's reader falls back to the MOBI6 half; what Moon+ does then is unknown.

Reading a book takes 20 to 250 ms, up to 0.8 s for the largest (Shakespeare's complete works, 5.7 MB).
