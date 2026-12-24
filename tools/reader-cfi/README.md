# reader-cfi

Writes down **the CFIs Grimmory's own reader makes** in EPUB and MOBI-family books, so that the Java code that makes and
reads them (`backend/…/moonsync/position/epub/`: `ReaderText`, `ChapterCfi`; `…/position/mobi/`: `MobiBook`) can be
checked against the reader and not against a second parser. Test-only: nothing here ships in Grimmory's image.

It runs the reader's code from this repo (`frontend/src/assets/foliate`) in headless Chromium, in Docker, on every
`.epub`, `.mobi`, `.azw` and `.azw3` of a folder. For each spine file or MOBI section it records the media type the
reader ends up with and, for every piece of visible text, the CFI of its first character and what is written there.

```
just reader-cfi fixtures                              # rewrite the committed captures
just reader-cfi capture /path/to/books /path/to/books # your own books
```

Rewrite the committed captures (`backend/src/test/resources/moonsync/reader/`, of the books in `moonsync/books/`)
when the reader's code or those books change; a difference in them means that the reader now counts differently.

`ReaderCaptureTest` compares every text of every file with what Java makes, except in the files whose places Java
itself doesn't call exact (`ReaderText`: entities the browser drops or replaces, another encoding than UTF-8, a
`&#13;` in a text, and in HTML a `<noscript>` or what jsoup reads in another way) and in SVG files; in `edge-cases.epub`'s file with
raw text (`<xmp>`), which the reader shows escaped, it compares only the CFIs. `MobiReaderCaptureTest` does the same for
MOBI books, except in sections that `MobiBook.isExact` doesn't vouch for. Both always run on the committed
captures; for your own books, set `MOON_READER_CAPTURES` to a folder with the books and their captures side by side
(as the second command writes them) and run the tests (`just api test-moon-position` passes the folder on). Don't
commit captures of books that aren't free: they contain some of the text.

## Output

`<book>.json` for an EPUB, `<book>.<extension>.json` for the others; one line per spine file or section in reading order:

- `type`: the media type the file is parsed as: `text/html` when it isn't well-formed XML, `null` when the zip doesn't
  have the file or a MOBI section has no content. An SVG file has no texts here: its places are unresolvable in Java.
- `count` and `sha256`: how many texts there are, and a digest of all of them (`<CFI>\t<text>\n`).
- `texts`: `[index, CFI, first 40 characters]`, all of them up to 40, every hundredth in a longer file, to find
  where a difference starts.
