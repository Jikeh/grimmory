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
| foliate's own output in Node: decoded text, size, media type and tree of every section (harness, `mobi-sections`) | the 3 committed books, and 53 local ones (Alice AZW is in both) | no difference |
| the reader's own CFIs in Chromium: every text of every section that is exact (`MobiReaderCaptureTest`) | the same | no difference; all sections of real books are exact |
| the text libmobi, Moon+'s MOBI library, makes of the book | the 53 local ones | the same text; in KF8 books, blanks between elements can differ |
| Moon+ on the phone: every probe of `alice-azw.json` and `alice-mobi.json` | both Alices | every probe at exactly its captured offset |

The local books are 21 conversions by Calibre (7 EPUBs as MOBI6, KF8 and joint), 28 of Project Gutenberg's own files (14
books in both formats) and 4 others. They aren't committed: not all are free. The comparison with libmobi's text was done
once, by hand. The one with the phone is a test (`MoonMobiDeviceTest`; Alice MOBI6 only runs where `MOON_LOCAL_BOOKS` has it).

## Which half of a joint file Moon+ reads

**KF8**, like Grimmory's reader. Moon+'s native loader (`libmloader.so`, the same file in 10.6 and 11.0) is the open-source
library libmobi. Its entry point (`Java_com_dozof_app_MLoader_load`) sets up libmobi with KF8 preferred, which is the
library's default, and never calls the function that switches to the MOBI6 half (`mobi_parse_kf7`). [disassembled]

The device fixture can't show it: in Alice AZW, both halves give the same text in all 15 chapters. In other joint files they
differ, often by the whole chapter list: in 6 of 8 others, libmobi finds only a single chapter in the MOBI6 half.

## What ticket 08 can build on

- **Moon+'s side.** Moon+ has libmobi unpack the book into HTML files and an NCX, and goes on as with an EPUB. With those
  files, the EPUB code (`MoonChapterAssembly`, `MoonChapterText`) gives the phone's offsets without any change
  (`MoonMobiDeviceTest`, on libmobi's output for Alice AZW and on the decoder's sections of both Alices). So Moon+'s
  position needs a port of the parts of libmobi that write the HTML and the NCX, not new offset rules.
  `mobitool -e <book>` (Debian package `libmobi-tools`) writes the same files as an EPUB, to compare the port with.
- **From one side to the other.** In a KF8 book, libmobi's file *i* is the reader's *i*-th section that isn't skipped. In a
  MOBI6 book, libmobi has one file, whose text is that of all sections one after the other. The decoder's sections, put in
  the place of libmobi's files, give the phone's offsets too, if a picture in MOBI6 gets an address as from libmobi (`src`
  instead of `recindex`): Moon+ doesn't count one without.
- **Moon+'s EPUB loader does three things only for MOBI books** (10.8, `Epub.java`, `isMobi`) [decompiled]: it takes
  `<mbp:pagebreak/>` out of the text, it allows files of 3 MB instead of 1 MB before it stops reading all chapters at once,
  and it doesn't add a file between two chapters again when it has been used.
- **To find out: chapter 0.** On the phone, Alice AZW opened on its cover, at offset 1. libmobi's text has no picture
  before chapter 1; it starts with a line break, so offset 1 is also its first word. If Moon+ adds the cover itself, offsets
  in chapter 0 count it.
- **Chapters** come from the book's compiled NCX (`INDX` records), which the decoder doesn't read yet: `MobiIndex` reads such
  records, but without their labels.

## Known gaps

None of the 53 books has any of these. For the first ten, `MobiBook.isExact(section)` says so, and a position in such a
section should count as unresolvable.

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
  position is a section without a place in the text, and it doesn't go to such a place either. Java decodes the text and
  calls it exact, and doesn't read that header: ticket 08 has to look for it.
- **A section the reader can't open**, because it refers to a picture or another part that the file doesn't have. Java decodes
  it and calls it exact, but there is no place in it to go to: ticket 08 has to look for such references.
- **Books with DRM** are refused (`MobiContentException`). Grimmory's reader doesn't notice the encryption and shows
  gibberish.
- **Books made to exhaust memory or time** mostly are refused too: more than 32 MB of text, 500,000 tags in a section, 100,000
  sections, a large section that goes on after many `</body>`, more in an index or a dictionary than any real book has
  (`MobiBudget`), or records that overlap. That isn't a guarantee: HTML can also be made to give a large tree from little text, and the code for EPUBs has no limits at all.
- **A KF8 book whose text isn't as long as it says** is refused as a whole. Grimmory's reader still opens the sections before
  the first damaged part.
- **Huffman compression and Windows-1252** are only covered by a synthetic book (`edge-cases-mobi6.mobi`): no real one
  was at hand.
- **A joint file without a header where its KF8 half should start.** Grimmory's reader, and Java, fall back to the MOBI6
  half; what Moon+ does then is unknown. If the header is there but damaged, Java refuses the book, while the reader may
  open either half.

Reading a book takes 20 to 250 ms, up to 0.8 s for the largest (Shakespeare's complete works, 5.7 MB).
