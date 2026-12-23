# Moon+ sync has its own EPUB CFI code; KOReader and Kobo sync keep Grimmory's

Status: accepted

Grimmory already converts EPUB CFIs for KOReader sync (`org.booklore.util.koreader`: `CfiConverter`,
`EpubCfiService`), and Kobo sync uses the same service to find the file and the share of it that a CFI stands for
(`KoboBookmarkLocationResolver`). Moon+ sync needs CFIs too, so it had to reuse that code, replace it, or stand beside it.

We keep both. Moon+ sync uses `ChapterCfi`, `ReaderText` and `MoonCfiConverter`
(`org.booklore.service.moonsync.position.epub`), and the KOReader code stays as it is, for KOReader and Kobo.
They don't do the same job:

- **KOReader's code goes between CFIs and KOReader's own pointers** (XPointers). It works element by element on
  text with its whitespace collapsed, which suits those pointers.
- **Moon+ needs the exact character**, both ways: its position is a count of characters. The CFI also has to count
  elements and characters in the tree Grimmory's reader has, and the reader parses most EPUB files as XML. In 26 of
  160 real books, a CFI counted in an HTML parser's tree leads to another paragraph of some file, or nowhere.

## Considered options

- **Reuse the KOReader code.** It would need character offsets in uncollapsed text and another parser, which is
  most of it, and every change could move a KOReader or Kobo user's position.
- **Replace it with the new code.** Possible later: CFIs from `ChapterCfi` are at least as exact. But the XPointer
  side and Kobo's would have to be written and checked on those devices, for features that aren't part of Moon+ sync.

## Consequences

- One purpose, one generator: a CFI for Grimmory's reader that comes from a Moon+ position is only ever made by
  `MoonCfiConverter`. New code that needs a CFI exact to the character should use `ChapterCfi` over `ReaderText`
  (package-private so far: open it up when something needs it), not the KOReader classes.
- The KOReader classes and their tests are unchanged, so KOReader and Kobo sync behave as before.
