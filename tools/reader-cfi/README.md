# reader-cfi

Writes down **the CFIs Grimmory's own reader makes** in EPUB and MOBI-family books, so that the Java code that makes and
reads them (`backend/…/moonsync/position/epub/`: `ReaderText`, `ChapterCfi`; `…/position/mobi/`: `MobiBook`) can be
checked against the reader and not against a second parser. Test-only: nothing here ships in Grimmory's image.

It runs the reader's code from this repo (`frontend/src/assets/foliate`) in headless Chromium, in Docker, on every
`.epub`, `.mobi`, `.azw` and `.azw3` of a folder. For each spine file or MOBI section it records the media type the
reader ends up with and, for every piece of visible text, the CFI of its first character and what is written there.

```
just reader-cfi fixtures                              # rewrite the committed captures and pages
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

## Pages

```
just reader-cfi pages /path/to/books /path/to/out [pages per book] [seed]
```

turns to random pages of every book in the reader, set up as in Grimmory (`pages.mjs` has the defaults of `style.service.ts` and `reader-state.service.ts`:
change them there, too), in windows of three sizes, and writes `<book>.pages.json` (the book's whole file
name). Per page: the CFI that Grimmory would save, the section, how much of the book comes before the page and before its end (`from`, `to`), 40 characters
before the page and from its start on, whether it starts with a picture (`pictures`: with which `<img>` and `<image>` tags of the file, from 0), and a passage selected on it, as for a highlight. `sectionFrom` and `sectionTo` are
as `from` and `to`, of the whole section, and `share` is how much of the section's text comes before the page. Blanks and what a stylesheet hides are left out of `before` and `after`, but not of the selection's text, which is
as the browser gives it. `ReaderPagesTest` brings these to Moon+; those of the committed books are in `moonsync/reader/pages/` (`just reader-cfi fixtures`).
There, `page-ends.epub` is a book only for this: in it, a browser says of things far on in a file that they are on its first page. `make_page_ends.py` makes it, and `fixtures` runs that first.

The other way round, it opens every CFI of `<book>.places.json` in the output folder, and fails where the reader is at another text or picture, or shows another page. Those that Java itself wasn't certain of are only listed.
`RandomPlacesTest` writes these. So for a folder of your own books, both ways:

```
export MOON_RANDOM_BOOKS=/path/to/books MOON_RANDOM_OUT=/path/to/out
just api test-moon-random                                     # Java's places; compares the two texts it knows
just reader-cfi pages "$MOON_RANDOM_BOOKS" "$MOON_RANDOM_OUT" # the reader opens them, and turns to pages of its own
just api test-moon-random                                     # Java compares those pages, too
```

Here the books have to be in the folder itself, not in subfolders. Don't commit pages of books that aren't free: they contain some of the text.

## Highlights of the phone

`just reader-cfi selections <folder with the test books>` selects in the reader what the phone's captures (`moonsync/device/`) have highlighted, and prints the CFIs, with
what comes before, as some words are in a book several times. `MoonCfiConverterDeviceTest` has those of the MOBI books, which Java has to give the highlights, too. Compare them
when the reader's code changes.

## Output

`<book>.json` for an EPUB, `<book>.<extension>.json` for the others; one line per spine file or section in reading order:

- `type`: the media type the file is parsed as: `text/html` when it isn't well-formed XML, `null` when the zip doesn't
  have the file or a MOBI section has no content. An SVG file has no texts here: its places are unresolvable in Java.
- `count` and `sha256`: how many texts there are, and a digest of all of them (`<CFI>\t<text>\n`).
- `texts`: `[index, CFI, first 40 characters]`, all of them up to 40, every hundredth in a longer file, to find
  where a difference starts.
