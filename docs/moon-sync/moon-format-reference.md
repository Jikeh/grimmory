# Moon+ Reader sync formats: `.po` and `.an`

What Moon+ Reader Pro writes to its Google Drive sync folder, and what its positions mean, for the formats
Grimmory syncs. Written for whoever implements the Moon+ position and highlight code (tickets 04–08, 16, 17,
19–21). Moon+ on an Android phone (Samsung Galaxy S25, Android 17): version **10.8**, and **11.0** for the device runs since
2026-12-23. The code of the two behaves the same except where this says so.

Every fact carries its source:

- **[device]**: seen on the phone with `tools/moon-device/`, with the fixture that shows it
  (`backend/src/test/resources/moonsync/device/<book>.json`, capture id in brackets).
- **[decompiled]**: read in the decompiled Moon+ 10.8 source (kept outside the repo); class and method named. 11.0 was
  compared with it on 2026-12-23; its classes are renamed (`tools/moon-device/DECOMPILE.md` has both names).
- **[disassembled]**: read in the machine code of one of Moon+'s native libraries.
- **[readsync]**: from readsync's notes (`docs/connectors/moon*.md` in the readsync repo), not re-checked here.
- **[reader]**: seen in Grimmory's own EPUB reader, run in Chromium (`tools/reader-cfi/`).
- **[unknown]**: not settled; says what is missing.

Fixtures: `ulysses.json`, `pride-and-prejudice.json`, `pinocchio.json` (EPUB), `alice-mobi.json` (MOBI6),
`alice-azw.json` (MOBI6+KF8), `cs-for-dummies-pdf.json` (PDF), `rendering-rules.json` (a made-up EPUB, on 11.0).

## Files

One pair per book in the sync folder, named after the book's **file name** on the phone:
`<file name>.po` (position, plain text) and `<file name>.an` (notes, zlib-compressed text). [device]

Moon+ uploads both when the reader is paused: closing the book, but also switching to another app. On this
phone a long-press opens the user's dictionary app, and that alone made Moon+ sync (the user saw its sync
toasts), so **every text selection causes an upload**. [device] The `.an` is only uploaded when a note
changed. [device, ticket 00] An unchanged `.po` is held back only for 5 minutes after its last upload; later, after
Moon+ was restarted, or on a forced "Sync to cloud" it is written again with the same content. So **a newer modified time
doesn't prove new reading**. [device, 2026-12-23: Pride and Prejudice closed unmoved after 35 seconds, 6 minutes and a
force-stop; decompiled `Sync.uploadCloudPositionFile`]

Moon+ remembers each file's Drive id: for 5 minutes without checking, and for 10 minutes if Drive still returns a file for
it. Both start again whenever it checks or uploads the file, so with regular use there is no upper limit. [decompiled `Gdrive.getGdriveFile`, `hasCachePref`] It doesn't ask Drive whether that file is in the trash, so after
a file is deleted and created again under the same name, Moon+ can go on using the deleted one. [device, 2026-12-30: closing a book
some 10 minutes after its `.po` was deleted made no new one, and closing it again 12 minutes after that did] **Replace a file's content, never the file.**

Moon+ only sees files that it made itself: it asks Google for `drive.file` and nothing more. A file that another app added to its
folder isn't in its lists, also when that app signed in as the folder's owner; Moon+ then makes a second one of that name. One that
Moon+ made stays visible when someone else renames, moves or rewrites it. [device, 2026-12-26, Moon+ 11.0; decompiled
`Gdrive.getGoogleDriveService`] What follows from that: "Spare files" in [the switches guide](switches-guide.md#spare-files).

## `.po`: reading position

### Grammar

| Format | Line | Source |
|---|---|---|
| EPUB (and every reflowable format) | `{device}*{chapter}@{split}#{offset}:{percent}%` | [device] all fixtures |
| PDF | `{device}*{page}:{percent}%`, `page` 0-based | [device] cs-for-dummies-pdf |
| optional suffix | `…%\|{webViewScrollOffset}` | [readsync]; [device, 2026-12-26] `…7@0#0:5.7%\|3016` in web view mode |

- `device` is a per-install random id; this phone always writes `1738611943423`. [device]
- `percent` has one decimal (`0.0%`, `32.6%`), except at the very end of a book, which is **`100%` with no
  decimal** [device: ulysses `po-end-of-book`, pride `po-end-of-book`]. The decimal is
  cut off, not rounded: 32.65% is `32.6%`. [decompiled `T.getPercentStr`; device: ulysses, starts of chapters III, XI and
  XII] Positions that Grimmory builds do both the same. Only replacing the percent of a position rounds like readsync's
  `f"{p:.1f}"` (`MoonPosition.withPercent`, for the differential harness).
- At the start of a chapter, an EPUB's `percent` is the share of the files before it by their size, as Grimmory's reader
  counts too. [device: ulysses, `MoonCfiConverterDeviceTest`]
- With Moon+'s page numbers for the whole book on, an EPUB's `percent` is a rounded whole number (`12%`), so `100%` can
  come before the very end. [decompiled `ActivityTxt.getEbookTotalPageCount`, `getPercentByPageNum`; not seen on device]

### `chapter`: index into Moon+'s chapter list

- It is the **position in Moon+'s chapter list, which comes from the NCX flattened in document order**, not
  the spine index. Nested entries count (Ulysses' Part I/II/III navPoints are chapters 2, 6 and 19). [device:
  ulysses, pinocchio `po-capitolo-uno-start` = chapter 3 while its file is spine item 5; agrees with readsync]
- **Content before the first navPoint is chapter 0.** In Pride and Prejudice, chapter 0 ("Pride & Prejudice"
  in Moon+'s list) is the title page's cover image **plus** the table of contents at the head of the next file,
  up to the first navPoint's anchor. [device: pride `po-chapter0-start`, `P0a`, `P0b`]
- **A navPoint pointing at an anchor inside a file starts the chapter at that anchor**, not at the file start:
  P&P "Chapter 1" → `split_000.html#filepos2884`, and chapter 1 offsets count from the anchor. [device: pride;
  ticket 00's "any of them, Mr. Bingle" at 1919 ≈ 1921 from the anchor, ~2603 from the file start]
- **Reading order follows the NCX, not the spine.** In Pinocchio the NCX lists Copertina, Colophon,
  Frontespizio, Capitolo uno…trentasei, Dizionarietto, Indice, while the spine has `indice.xhtml` and
  `pre.xhtml` between Frontespizio and Capitolo uno. Moon+ shows Frontespizio (1 page), then Capitolo uno.
  [device: pinocchio]
- **The last navPoint's chapter runs from its file to the end of the spine.** Pinocchio's last navPoint,
  "Indice", points at spine item 3, so chapter 40 is `indice.xhtml` + `pre.xhtml` + every chapter again +
  `diz.xhtml` + `titoli_collana.xhtml`: ~130 pages, status line 99.2% on its page 4. Files with no navPoint
  (`pre.xhtml`) are only reachable inside it. [device: pinocchio `po-indice-p4`, `Pi7`, `po-end-of-book`]
- **What a chapter contains** [decompiled `Epub.getChaptersFromOpf`, `checkChapterAdditionalText`,
  `getChapterTextWithIDTag`, `getMoreContentFromNextID_Tag`, `recheckChapters`; device: pride, pinocchio]. Ported
  in `MoonChapterAssembly` (ticket 04); each piece of a chapter's HTML is traced back to its spine file:
  - Each file contributes its `<body>` content (`T.getHtmlBody`).
  - A chapter with a `#fragment` starts at the tag holding that id (found by string search for `id="…"`,
    `name="…"`, then bare quotes) and steps back over opening tags directly before it; it ends at the next chapter's
    id tag when that chapter is in the same file. A fragment within the first 500 characters of the body (or 100 and
    a quarter of it) of a file the previous chapter isn't in is ignored: the chapter starts at the body start.
  - Spine files between a chapter's file and the next chapter's (or an earlier-in-the-spine later chapter's: that is
    why Pinocchio's "Frontespizio" stops before `indice.xhtml`) are appended to it, each after `<a name=FILE>` and the
    page break `<hr2>`. With at most two files between, only files no chapter claims are appended; with more, every
    one of them is, already-used chapters included. That is the repeat in Pinocchio's chapter 40: `indice.xhtml` then
    every file to the spine end.
  - Unclaimed files before the first chapter's file are chapter 0; so is the body before the first chapter's
    anchor when longer than 100 characters (P&P: title page, `<hr2>`, the table of contents). The head of a file
    before a later chapter's anchor goes to the chapter before it. Either needs 80 characters of HTML, or 40 (chapter 0)
    or 20 characters of text as Android's own `Html.fromHtml` renders it, with two line breaks around each block
    (`getTextBeforeTag`).
  - Every chapter but the front matter has its HTML comments removed (`ifContentEmpty`), and becomes
    `<center><h2>title</h2></center>` when fewer than 200 characters, no text, no image and no copy of the title (in an
    attribute) are left. A title over 403 characters is cut to 400 and "...". Without a usable NCX the title comes
    from elsewhere (a contents page, the file's `<title>`, the book's name), which isn't ported: such a chapter, in no
    library book, stays without text here.
  - `<hr2>` adds no character itself: it is a paragraph break plus a zero-width page-break span
    (`HtmlToSpannedConverter`).
  - Pinocchio's chapter 40, chunk 2: the device's end-of-book offset (65,889, at the last page's start) is ~1,300
    characters past a plain count of that chunk of the assembled chapter. The markers shift the chunk cuts and explain
    ~500 of the original ~1,900-character gap; the rest is the glossary (`diz.xhtml`): a two-column table whose first
    cells Moon+ pads with no-break spaces to its font's text widths (see `offset`), the only part of the chunk Moon+'s
    renderer doesn't make reproducible. Up to the table, the chunk renders exactly (`MoonChapterTextDeviceTest`).
    [decompiled `HtmlToSpannedConverter.dealTableContent`; device: pinocchio `po-end-of-book`]
  - Not ported (reported as unsupported, never guessed): books whose NCX Moon+ picks by file name differently from
    the OPF, or reads where readsync can't (not named in the OPF, no namespace), or reads differently (a navPoint
    outside `navMap`/`navPoint`, several `content`s, a `content` with other attributes but no `src`, a `%23` in a
    `src`); books Moon+ reads through an EPUB 3 nav document (no usable NCX; a nav at least as long as the NCX
    whose entries differ, or that ends at an `<a>` without `href`; a nav that doesn't parse here, which Moon+'s parser
    may still read); a one-navPoint NCX over at most two spine files; and books whose Moon+ chapter numbers differ from
    readsync's: front matter one side counts and the other doesn't, a navPoint whose file isn't in the zip or whose
    label has no text, a bare `#`, fewer than two resolving navPoints, or chapters `deleteBrokenChapters` drops.
    [decompiled `Epub.getTocFilename`, `addNCXChapters`, `getCName`, `getChapter`, `getChaptersFromOpf`,
    `recheckChapters`]

  - When Moon+ takes the EPUB 3 nav over the NCX (a nav at least as long, with the same entries), the chapters
    carry the nav's labels and nesting. [decompiled `Epub.getChapters`, `addEpub3NCXChapters`]

### `split`: chunk of an oversized chapter

Moon+ cuts any chapter whose `<body>` inner HTML is longer than 100,000 characters into chunks and shows one
chunk at a time. [device: ulysses; [decompiled] `A.adjustChapterHtml`, `A.createSplitHtmls`; agrees with
readsync]

- The input is the `<body>` inner HTML (`T.getHtmlBody`), measured in Java `char`s. [decompiled]
- From position 100,000, the cut goes at the next `<p` (then `<P`, `<div`, `<DIV`, tried in that order). If the
  first one found is more than 20,000 characters further on, Moon+ cuts right after the next `>` instead. The
  next chunk's search starts 100,000 after the cut. [decompiled; device: ulysses XV chunk @3]
  - Because the `<p` search comes first, a `<div` closer than a distant `<p` is not used. [decompiled] readsync
    takes whichever comes first.
  - The `>` fallback can cut **mid-paragraph, right after an opening tag**. Ulysses XV chunk @3 starts
    "He touches the keys again." after an opening `<i …>`; Moon+ draws it in roman, outside its table. Nothing
    re-opens the cut `<i>` or table. [device: ulysses `po-xv-chunk3-start`, `U5`]
  - Only an unmatched opening `<div …>` tag is carried into the next chunk: the last `<div` of the cleaned chunk
    (searched up to the search start, not past it), when no `</div` follows it. A chunk with no `<div` at all
    leaves the previously carried tag in place. The carried tag doesn't move the next cut. [decompiled] readsync
    shifts its next search start by the carried tag's length.
  - Each chunk is cleaned (`A.cleanHtml`, as below) before the carried tag is looked for. A chunk shorter than
    200 characters with no visible text (`T.html2Text`: entities aren't decoded, so `&nbsp;` counts as text) is
    dropped and not numbered; in practice only the last chunk is that short. [decompiled]
  - A chunk longer than 500,000 characters (no tag anywhere after the search start) is cut to its first 200,000.
    [decompiled]
- 100,000 is the default of the preference `maxHtmlChapterSize5`. [decompiled `A.java`] Every chunk boundary
  seen on this phone matched 100,000. [device]
- Chunks are numbered from 0. Offsets **restart at 0 in each chunk**: the `.po` at a chunk's first page is
  `{chapter}@{split}#0`, and its first character is position 0. [device: ulysses `po-xii-chunk1-start`,
  `U3`, `po-xv-chunk3-start`, `U5`]
- Each non-final chunk ends with a visible `[n/N]` marker (blue, after a line break) when the chapter is under
  2,000,000 characters. [device; decompiled]
- A chapter merged from several files (Pinocchio's chapter 40) is split the same way: the end of that book is
  `40@2#65889`. [device: pinocchio `po-end-of-book`]

### `offset`: character position in the chunk's rendered text

`offset` counts characters in the text Moon+ renders for the chunk (its `Spanned` buffer), not raw HTML and not
bytes. [decompiled `MRTextView`; readsync; device]

- **Positions don't depend on display settings** (except after a padded table or an image of in-between width, below). The same text got the same
  position at the user's settings, at font 24 / line spacing 12 / margins 60, and in landscape, and highlights
  made at one setting land on the same words at the others. [device: pride `P1`/`I1` 396, `P2`/`I2` 0, `P3`/`I4` 934, `P5`/`L3` 2508,
  `L1` 1349 = "To-morrow" 1346 + 3] These settings do change the text [decompiled `A.java`]:
  - "Trim blank space": inferred from an annotation (`MoonRenderModeInference`), because the flags in the `.an` header
    don't always match the text the annotations were made on.
  - "Indent paragraph": assumed off, whatever the header says. When it is on, Moon+ drops an ideographic space that
    opens a piece of text, so a book that indents its paragraphs with those would be off. No line of 160 real books
    changes.
  - "EPUB page numbers" (`epubPageNum`, on by default): print page numbers at page breaks. Assumed on, and reported as inexact.
  - Off by default, and the renderer assumes that: Moon+ Pro's name replacement (`do_names_replacement`, rules per book
    and for all books, applied to the chunk's HTML before it is rendered), the conversion between Simplified and
    Traditional Chinese, footnotes in the chapter (`footnoteInChapterText`: footnote
    `<aside>`s stay), "disable CSS" for alignment or for other styles (no breaks after aligned text, no drop caps), and
    "fit image to screen" (`fitImageToScreen`: small images get a line of their own too).
- In the `.po`, `offset` is where the page on screen starts:
  - At the user's settings and in landscape it is the page's first character [device: pride
    `po-baseline-ch2-p2` 1993 = `P4`; `po-inv2-ch2-p2` 1368 = the quote before `L2` "Aye" at 1369].
  - At line spacing 12 it was the start of the page's **second** line (534, page starting with "mother" at 500)
    [device: pride `po-inv1-ch2-p2`, `I3`]. So a `.po` offset can point a line past the visible top; matching
    must tolerate that.
  - A chapter that opens with an image has `offset` 1 at its first page (`0@0#1`) [device: pride
    `po-chapter0-start`]; otherwise a chapter start is `#0`.
- What counts as a character [device, all matching a whitespace-collapsed tag-strip of the source]:
  - one per precomposed accented letter (NFC), guillemet, curly apostrophe and `…` [pinocchio `Pi2`–`Pi6`], and
    per dash (`―` U+2015) [ulysses `U3`, `U4`];
  - invisible characters count: Ulysses' `U+FEFF U+200A U+FEFF` before "…" are 3 characters [ulysses `U4`];
  - a paragraph break is **one** character [ulysses `U4`, pride `P3`];
  - headings are part of the text: "Chapter 2" / "Capitolo uno" are at position 0 [pride `P2`, pinocchio `Pi1`];
  - a line holding only `&nbsp;` is not in the text (`.an` header `trim:true`) [pride `P0b`].
- **The renderer** (Moon+ `A.cleanHtml`, TagSoup, `HtmlToSpannedConverter`), ported in `MoonRender` with
  `Rules.MOON` (11.0's rules where the two differ) and checked against every probe of the three EPUB fixtures and every
  page start whose first words were noted (`MoonChapterTextDeviceTest`). Those are from 10.8; what this section says of
  11.0 is from its code only, except where a device run is named. [decompiled; device]
  - Cleaning: soft hyphens removed (a `&shy;` stays); with "trim blank space", newline runs right after a `>` and
    right before a `<` removed; blanks at the start, and trailing `<br>`s and blanks, no-break and ideographic spaces included, removed
    (`A.deleteEndBreak`; not from a text over 100,000 characters). A chunk is cleaned before the carried `<div>` is put
    in front of it, and again after. Then TagSoup parses the chunk. [decompiled]
  - TagSoup's reading of the markup moves offsets, so `MoonChunkParser` uses the same parser: the public TagSoup
    1.2.1, corrected where Moon+'s copy differs (30 entities it doesn't know, such as `&COPY;` and `&LT;`, stay as
    written; it knows `&race;`; `<noscript>` is a plain block). One difference isn't corrected, the only one between the
    two scanners' state tables: for Moon+ `]]]>` doesn't end a CDATA section, whose text is reported inexact anyway. Its events are the same as those of Moon+'s copy on all 7,923 chunks of a
    160-book library. What differs from an HTML5 parser, and so from the browser's text:
    - Text arrives in pieces: one ends at every tag and every `&`, and after some 180 characters.
    - A reference to a control character (`&#13;`, `&#10;`, `&#9;`) gives nothing.
    - `<a id="x"/>`, `<h2/>` and the like end at once.
    - Whitespace where the open element can't hold text (`ul`, `ol`, `dl`, `table`, `tr`, …) is ignored; a chunk that
      starts inside a table, list or definition list gets the missing container.
    - A block inside a heading ends the heading; a stray `</p>` is nothing; `<pre>` keeps its first newline.
    - An element TagSoup doesn't know (`section`, `figure`, `nav`, …) that opens the chunk ends with the chunk.
  - Text: runs of space, tab and newline collapse to one space (none at the start of a line); other characters,
    no-break spaces included, are kept. With trimming, a piece of blank text shorter than 5 characters
    right after a line break is dropped (a `&nbsp;` paragraph, pride `P0b`; also one with five `&nbsp;`, five pieces). The text of a `<script>` is shown; `<style>`, `<rp>` and an
    `epub:type="footnote"` `<aside>` are not.
  - Line breaks (with trimming, a break is added only where the text doesn't already end in one):
    `<p>` and `<div>` before and after (the first `<p>` of a table cell adds none, nor does a `</p>` in a cell that starts after some text); `<br>`; a heading before (an
    unconditional one with trimming, unless the text is at most one character long) and a blank line after;
    `<dt>`, `<dd>`, `<blockquote>`, `<figure>`, `<figcaption>`, `<ul>`/`<ol>` before and after, `<li>` before — even
    at the very start of the text; `<table>`, `<tr>`, `<dl>`, `<pre>`, `<nav>`, `<hr2>`; `</fieldset>`.
  - Characters Moon+ adds: `───` between two line breaks for `<hr>` (the first only where the text doesn't already end in
    one, but also at its very start); U+3000 and a space at the end of each table cell,
    unless the text is empty or ends in a line break there;
    one U+FFFC for each `<img>` (with a `src`), SVG `<image>`, `<audio>`/`<video>` with a source; the `[n/N]`
    marker after a line break. Trailing blanks at the end of a chunk are trimmed; Moon+ then adds one line break if
    the chunk ends in the lines of a drop cap or in a border or background, which `MoonRender` leaves out.
  - Without trimming (2016-era Moon+, readsync's nine 1984 highlights): the breaks of `<br>`,
    `<nav>`, `</table>`, `</tr>`, `</dd>` and `</fieldset>` are unconditional; `<p>`, headings, `<table>`, `<pre>`, `<dl>`,
    `</figure>` and `</figcaption>` bring the text to a blank line (nothing is added at its start or after two breaks); those of `<div>`, lists, `<dt>`, `<blockquote>`,
    block `<span>`s and media, and the one before a `<dd>`, `<figure>` or `<figcaption>`, are still added only where
    the text doesn't end in one. All nine land exactly under these rules too (`MoonRenderRealFixtureTest`). In 10.8 and 11.0 a
    paragraph with margins, padding, a border, a background or (with "indent paragraph" off) a `text-indent` would get
    one break instead of two
    (`CSS.hasParagraphProperty`), which contradicts those highlights, whose paragraphs all have margins; the text
    follows the highlights and is reported as inexact from the first such paragraph, or from an empty element of that kind.
    Moon+ takes a `border`'s style by its place (`CSS.Style.Border`): `none` elsewhere, as in `black none`, is a border.
  - CSS: an element's `display: none` (or `visibility: hidden`) drops its text, `display: block` on a `<span>` and
    `display: inline` on a `<div>` change its breaks, `white-space: pre-wrap|pre-line` keeps spaces. Both the
    `style` attribute and the book's stylesheets count, for `blockquote`, `p`, `div`, `fieldset`, `code`, `span`,
    `section`, `aside`, `figure`, `figcaption`, `dl` and headings. On `ul`, `ol`, `li` and `nav` only `display: none`
    counts (as does a `hidden="hidden"` attribute), and on `li` also `text-align`; on images, `display`,
    `float` and the size, of which the last `width` and `height` named in a rule win; on `<audio>` and `<video>`,
    `display` and `float` in the `style` attribute only. (`MoonCssStyle`)
  - Stylesheets are matched **loosely** (`MoonStylesheet`): of a selector with ancestors only the parts next to the
    element are tested, so Ulysses' `section.copyright-page blockquote p span { display: block }` turns every
    `blockquote p span` of the book into a line. In chapter XII that is +1 before page 13, +3 in the letters and
    −8 in the poem. [device: ulysses `po-xii-p13` 24,956, `po-xii-p18` 35,533, `po-xii-p34` 68,204] Several
    classes match one by one and all together in the attribute's order; `:` selectors are ignored; the conditions
    of `@media`/`@supports` are ignored and the first rule inside such a block is lost. A chapter gets the
    stylesheets its files link, the files they `@import` (10.8 didn't find one written `url(name.css)` without quotes, 11.0
    does [device: rendering-rules `po-imported-styles-p2`]), and each file's first `<style>` block. Its files
    (`Chapter.usedFiles`) are not always all it shows: of several spine files appended when it is read, those another
    chapter counts as its own bring their text but not their styles. A chapter whose title replaces its empty text
    (`ifContentEmpty`) gets none.
    (`MoonChapterResources`) [decompiled]
    - Not reproduced, and not reported as inexact: Moon+ caches styles under a sum of hash codes
      (`MyHtml.getSecCacheName`), so an element can get the style of another one looked up before it, such as a `<p>`
      that of its parent `<dd id="x">`. No line of 160 real books changes; in random documents it is very rare.
  - Alignment: `<center>`, and an element with `text-align` or `align` (not an inline `<span>`, not in a table),
    ends its line; so does a `<li>` with `text-align`. [decompiled]
  - An element whose `epub:type` contains "title" is centred and so ends its line (not a heading, an inline `<span>` or
    anything in a table). Since 11.0 not when it contains "titlepage"; 10.8 centred title pages too.
    [decompiled `HtmlToSpannedConverter.startCSS`; device, 11.0: rendering-rules `po-title-page-p2`]
  - An `<ol>` is never taken off Moon+'s stack of open elements, so an element of the same name around it can end with
    the wrong style: `<div style="display:none"><div><ol>…</ol></div>…</div>` stays visible. [decompiled]
  - An image wider than a third of the page gets a line of its own (a break before and after); a narrower one
    stays in the text. `width: 100%` counts as the parent's width when that is a percentage; other percentages count
    from 1 to 99 only, by their whole number. Since 11.0 the `width` and `height` attributes count too, for an image that
    has a style (any rule in the chapter's stylesheets, a `style` attribute, or `align="left|right"`) and where that sets no
    size: a percentage from 1 to 99 (`width` only), `em` or `pt`. The height counts only without a width; since 11.0
    any `width` attribute is one, so `<img width="600" style="height:3em">` keeps its file's size (`MoonRender` reports
    that one as inexact). [decompiled; device, seen on 11.0 on 2026-12-23 for a percentage: the 200-pixel Instagram icon
    with `width="3%"` in Pinocchio's colophon is tiny and stands in its line; rendering-rules `po-width-percent-p2`] In a small
    test book, 1,200-pixel images with `width="2em"` and with `height="12pt"` each had a line of their own. That is one size of each,
    not a rule, so any size in `em` or `pt` is still reported as inexact. [device, 11.0: rendering-rules `po-width-em-p2`, `po-height-pt-p2`] Images with `display: block`
    always get one, and so do `<audio>` and `<video>`, unless they have `alt="nobreak"` and no `display: block`. In a
    chapter that is nothing but one image (under 600 characters of HTML, at most one character of text), neither the image nor a player beside
    it gets breaks. Pride and
    Prejudice's cover reads "line break, U+FFFC, line break". [device: pride `P0a`; decompiled]
  - Drop caps: one or two characters with `float: left|right` at the start of a line lose the blanks inside the
    floated element, and the breaks and blank text after it. If another float ends in the same line, the drop cap is
    undone: Moon+ puts its original content back in front of it, so the text has it twice (`TThere`), and the second
    float isn't one (`removeFloatInSameLine`). The copy also brings back the starts of elements that have ended since
    then, so a later alignment can end from there. [decompiled]
- **Not reproducible, or not certain, so reported as inexact** from where they start (`MoonRendered.exactLength`; ruby makes the
  whole chunk inexact):
  - A table of at least two rows with text in the first cell and at least two cells in its last row: Moon+ pads
    each first cell with no-break spaces up to the widest one's width, **measured with the screen's font**
    (`dealTableContent`). Positions after such a table depend on the display settings.
    Ulysses XV (a play set as one two-column table, 645,565 characters) and Pinocchio's glossary are such tables:
    the device's offsets after them are hundreds to thousands of characters past an unpadded count.
    [decompiled; device: ulysses `U6`, `U7`, `po-xv-chunk2-last-page`, pinocchio `po-end-of-book`]
  - EPUB 3 page breaks (`<span>`/`<div>` with an id starting "page" and `epub:type` "pagebreak", an empty `<a>`
    without `href` and such an id): Moon+ inserts the print page number when its "EPUB page numbers" setting is on
    (the default), and nothing in its files tells whether it is. The text has the numbers: up to two line breaks, the name, a
    blank and a line break. The name is that of the entry in the nav's `page-list` with the id's first number in its name, else
    "Page 106", or the id itself when it has no number above 0 (`Epub.getPageListTitle`). Moon+ has no `page-list` when a `nav` before it has no `epub:type`,
    or when an `<a>` without `href` ends its reading of the table of contents (`Epub.getChaptersFromToc`). [decompiled; device: Moon+ 11.0, Project Gutenberg's
    book 16248 (EPUB 2 with pictures), 2026-12-28, with `just api test-moon-phone-places`: two highlights after 17 and 18 of them are where they should be with
    the numbers, and 188 to 200 characters off without]
  - Ruby annotations. [decompiled]
  - An image in a line of text whose width doesn't settle whether it gets its own line on every screen (83 to
    499 pixels; at least twice as tall as wide and either that wide or 500 pixels tall, because Moon+ fits tall images to
    the page; a size in other units, a `width` near a third of the page, a `height` of at most 20%, or
    `display: inline|inline-block`; one whose file name several images have, when their sizes don't all lead to the same; one that is missing or unreadable;
    one with a `duokan` class and an `alt`; inside a link, when its class or the image's names a footnote, Moon+ may
    shrink any image to the line's height), a floated image, and an image on the web, which is followed by a "download"
    label in the phone's language. [decompiled]
    - Not reported: on some phones held sideways (a page over 1,500 pixels wide), an image of 500 to 545 pixels stays in
      its line. It is taken to have its own, as it does upright (pride's cover, 501 pixels). [decompiled; device: `P0a`]
    - Not reported: an image whose size Moon+ reads differently or not at all: a GIF whose first frame is smaller than
      its canvas (Android is thought to use the canvas; not checked on a device), a TIFF, and a bitmap in a file named
      `.svg` (Moon+ shows an icon for both). None in a 160-book library.
  - Text that Moon+ and an HTML5 parser read differently, since the plain offsets come from the latter: named
    references only one of them knows, a `<` that is text to one and a tag to the other, a `<script>` or `<style>` that
    ends elsewhere, text right after `</body>`, text only Moon+'s parser reads (a CDATA section's: a comment to an HTML
    parser), and text in a table outside its cells (an HTML parser puts it in
    front of the table, so this starts at the table's first text). [decompiled]
  - Text a file has at a place where its chapter, parsed alone as Moon+ does, has a script or nothing: a chapter that
    starts inside an unclosed `<textarea>` or `<title>` (`MoonChapterText`).
- **Offsets ↔ plain text** (`MoonRendered`): a plain offset maps to the rendered position of that character, past
  the line breaks Moon+ inserted before it; a rendered offset on an inserted character maps to the next plain
  character. readsync's table maps a paragraph's first character to the break before it, one short.

### Status line vs `.po`

Moon+'s status line ("XII (42/58)", "37.2%") is not reliable across chunks: the same Ulysses page showed 1/24,
41/58 and 42/58-style counts, and Pinocchio's chapter 40 showed 99.2% on its 4th of 130 pages. Use the `.po`.
[device: ulysses notes]

### Forced "Sync to cloud" can upload a stale position

Right after a chapter-list jump, or a page turn back into the previous chapter, "Sync to cloud" uploaded the
**old** chapter's start (`3@0#0`, `14@0#0`) while the screen showed another page; closing the reader uploaded
the real position. [device: ulysses `po-forced-sync-stale-after-jump`, `po-forced-sync-stale-after-prev`]

### What Moon+ does with a downloaded position

[decompiled `Sync.notifyNewCloudPosition`, `ActivityTxt.showHintForCloudPositionSync`; both versions]

- An automatic download (opening the book, resuming) ignores a position with the phone's own device id; "Sync from
  cloud" doesn't. A position with another id is asked about in all three cases. [device, 2026-12-23, see the
  [checks on a real phone](switches-guide.md#checks-on-a-real-phone)] Why positions readsync wrote with the phone's id were applied
  is not known.
- After a jump Moon+ uploads its own percent for the place, not the one it was sent: `5.0%` came back as `4.6%`. [device,
  2026-12-23]
- Moon+ saves the position as its own first, and then asks whether to jump when it is more than 80 characters away or in
  another chapter or chunk; for a PDF, on any other page; in WebView mode, at another scroll offset. At the
  same scroll offset, WebView mode takes over the cloud's chapter and offset without asking and uploads them as its own
  on close. A file without a scroll offset counts as having the one the phone last saved.
- **It never asks for chapter 0, chunk 0, offset 0** (a PDF's first page too): it stays where it is and uploads that on
  close, unless it uploaded the same position less than 5 minutes ago. So Moon+ can't be sent back to the very start of
  a book. A phone that is itself at 0/0/0 is asked like any other.

## `.an`: notes, highlights and bookmarks

zlib-compressed UTF-8 text. [device; readsync]

### Header

Three lines, then records: the book file's size in bytes, `indent:<bool>`, `trim:<bool>` (Moon+'s
"indent paragraph" and "trim blank space" settings). This phone writes `indent:true`, `trim:true`. There is no
header when the book has no live notes; then the file is only `*DELETED*` records.
[device: all fixtures, ulysses `del-U1`; [decompiled] `BookDb.exportNotesToText`]

### Live record

`#`, then 16 lines in the `notes` table's column order [device; [decompiled] `exportNotesToText`; readsync]:

| # | Field | Seen on device |
|---|---|---|
| 0 | id | increases across books and sessions on this phone (130, 155…188) |
| 1 | title | EPUB title for highlights ("Ulysses", "Pride & Prejudice"); **file name** for bookmarks |
| 2 | path | `/sdcard/Books/MoonReader/TEST/<file>` |
| 3 | lowercase path | |
| 4 | chapter | as in `.po` |
| 5 | split | as in `.po` |
| 6 | position | start offset, as in `.po` |
| 7 | length | characters selected (a paragraph break counts 1); a bookmark's is `0` |
| 8 | colour | `1996532479` for the user's current style |
| 9 | time | creation, ms since epoch |
| 10 | bookmark | bookmark name; empty for highlights |
| 11 | note | note text; newlines stored as `<BR>` |
| 12 | original | the selected text; a paragraph break inside it is stored as `<BR>` [pride `P3`] |
| 13–15 | underline, strikethrough, bak (squiggly) | `0`/`0`/`0` for the default style |

### Note slot

Confirmed on Moon+ 10.8 uploads [device: `backend/src/test/resources/moonsync/format/notes/`, steps 01–13,
checked against the app's own `notes` table; [decompiled] `BookDb.exportNotesToText`, `alGet`]:

- The note is **always field 11**, between bookmark (10) and original (12), empty or not. Records are read by
  position; readsync's "strip blank lines as padding" would move a real note into the text.
- Export replaces `\n` with `<BR>` in **every** column; import turns every `<BR>` back into `\n`
  (case-sensitive). There is no escape for a literal `<BR>`: typed into a note, it comes back as a line break.
- Note text is stored exactly as the text box returns it, never trimmed. Every sample note and bookmark name
  ends with a space; it comes from the phone keyboard, not Moon+ (`PrefEditNote`). Accents, quotes, `#$*:`
  and emoji are stored verbatim.
- A bookmark keeps its name in field 10 with empty note and original; a squiggly highlight has `bak` `1`.
- An edited note rewrites the same record; the old text isn't kept anywhere.
- Deleted records write the note unescaped (real newlines), but import still decodes `<BR>`. Grimmory writes
  every note `<BR>`-encoded, deleted records included, so each record keeps Moon+'s fixed 16 lines;
  Moon+'s own deleted records with a note of two lines are left verbatim while unchanged, but left out of a
  file that had no header until then; those with more lines are always left out ("Import").
- Grimmory treats `\r\n` and `\r` as line breaks when encoding (Moon+'s `readLine` would split on them).

In code: `MoonAnnotationRecord.noteText()` / `highlightedText()` decode, `withNoteText()` encodes; the raw
`note()` / `text()` stay as stored.

### Deleted record

`#`, `0`, `0`, `0`, `0`, chapter, split, position, `0`, `0`, time, bookmark, note (newlines **not**
escaped), `0`, `0`, `0`, `*DELETED*`. Written for deletes through the trash-bin icon, the note popup's Delete
and the Bookmarks panel's ⋮ → Delete. It keeps chapter **and split** [device: ulysses `del-U1`, `del-U5`;
ticket 00]. Moon+ keeps deletions in memory only until the book is reopened, so only the next upload carries
them. [device, ticket 00; [decompiled] `deletedNotesToText`]

To delete a highlight on the phone, Grimmory writes such a record into the file (`MoonAnnotationRecord.asDeleted`), with an empty note, and the title and path of
the highlight, which Moon+ doesn't read. The file has to have a header. Only leaving the highlight out does nothing ("Import").

**A delete can stay without an upload** [decompiled `Sync.uploadCloudNoteFile`, `dealUploadedCloudPosition`, `ActivityTxt.onPause`]. Moon+ remembers in memory that notes changed
(`A.hasNewNoteForUpload`), and forgets it when the app ends. It forgets it, too, right before it uploads the notes, and never looks whether that worked. It only gets there after the position was uploaded, and
doesn't try to upload anything within 1.5 seconds of coming back to the book. The cloud's file then still has the highlight, and the next time that the book is opened, the import puts
it back on the phone. A second delete works. If the import comes while the book stays open, as after coming back from another app, Moon+ still has its record of the deletion: its next `.an` has the highlight
live next to that, with the same time, and the highlight goes when the book is opened again. Stopping the app right after a delete does this every
time [device, 2026-12-30]. It fits what was seen on the device once before: the first round of deletes in Pinocchio didn't upload, the second did.

### Notes that share a (chapter, split, position) get lost

A highlight created at the same chapter, split and position as another note **silently disappeared**: no
`*DELETED*` record, gone from Moon+'s own list [device: pride notes]:

1. A highlight on the "Chapter 2" heading (2/0/0), where the bookmark "Driver bookmark 2" already was: both
   vanished.
2. Highlights re-created at 2/0/0, 2/0/396 and 2/0/934 while the cloud `.an` still held `*DELETED*` records
   for those positions: each was gone after the reader next resumed (one had already been uploaded once).
3. Once an upload without those `*DELETED*` records had replaced the cloud file, the same highlights stayed.

Why [decompiled; the emulator, which follows this code, loses the notes in cases 1 and 2 and keeps them in 3]: when the
reader resumes (including after the dictionary app), Moon+ downloads the cloud `.an` and imports it
(`BookDb.importNotesFromText`), as described under "Import". A `*DELETED*` record deletes whatever is at its position,
the new highlight included. A highlight is compared with the first note at its position; if that is the bookmark, both
are deleted, and the highlight isn't put back because Moon+ still finds it in its list in memory. By the same code,
"Add new bookmark" on a page that has a bookmark replaces it, and the new one is gone from the phone after the next
resume, while the `.an` still has it live next to the old one's `*DELETED*` record. [device, 2026-12-30]
Consequences for Grimmory:
- never write two notes at the same (chapter, split, position);
- take a `*DELETED*` record for a position out of the `.an` in the same write that puts a note there, as when a deleted highlight is restored
  (`MoonHighlightSending`);
- take such a record out, too, when Moon+'s own file has it next to a live note at the same position (a note deleted and made again): opening the book
  would delete the live one;
- a highlight that was next to another note, or to the `*DELETED*` record of a highlight, and is gone from the next upload wasn't deleted by anyone
  (`MoonHighlightPlan.atRiskTime`);
- never write a `*DELETED*` record where the phone has two notes: both would go.
- a `*DELETED*` record has the highlight's time in the `.an` only if the book was opened again since the highlight was made or changed. Otherwise it has an
  earlier one: Moon+ gives the stored note a new time, and not the one in memory (`BookDb.insertNote`, `A.removeNote`) [decompiled 10.8; not yet seen on
  the device].

### Import

What Moon+ does with a downloaded `.an` [decompiled `BookDb.importNotesFromText`, `differentNote`,
`confirmNoteNotExistAgain`]:

- The first line is the book's size. When it isn't a number, as in a file of only `*DELETED*` records, nothing is
  imported; when it is more than 100,000 bytes off the phone's copy, neither. Moon+ doesn't say so. Nothing else in the header is read.
- Records are read line by line at fixed places, and `<BR>` becomes a line break. A field that should be a number and
  isn't ends the import; what was imported before it stays.
- A record is looked up by chapter, split and position (a bookmark among bookmarks only). The same bookmark name,
  note, colour, style and length there: nothing changes. Something else there: it is deleted and the record is added. The
  highlighted text isn't compared.
- Notes the file doesn't mention stay. Added notes get the file name as their title and the phone's own path.
- **A `*DELETED*` record whose note has two lines is misread**, because Moon+ doesn't escape the line break: every
  field after it is one line off, so instead of a deletion Moon+ adds a note of length 0, with the first line as its note
  and the second as its text. Moon+ doesn't show it, but its next upload has it as a live record. A live record of
  length 0 without a bookmark name is therefore not a highlight. [device, 2026-12-30] A note of three lines ends the import instead, and what was
  imported before it is only shown the next time that the book is opened. Grimmory leaves such a record out when it writes the file.
  [three lines: not yet seen on a device]

## Text selection quirks (for the device driver and probe design)

- Long-press selects a word. Word boundaries break at a curly apostrophe ("I’m" → "m", "C’era" → "era"), at an
  em dash ("—That’s" → "That’s") and at a hyphen ("To-morrow" → "morrow"). [device]
- The end handle snaps to the character boundary nearest the drop point; dropping on the last glyph's ink edge
  often loses a final full stop or comma. [device]

## Differences from readsync's notes

- **Reading order and chapter contents when the NCX disagrees with the spine** (Pinocchio) aren't in readsync's
  notes: chapter index and reading order follow the NCX, and the last navPoint's chapter runs to the spine end.
- **A chapter's text spans files**: readsync measures an offset inside the chapter's first file and clamps it to
  that file's end; Moon+ assembles the chapter from several files (see "What a chapter contains"), so Pinocchio's
  `Pi7` (40@0#5578, three files into chapter 40) can't be reached the readsync way.
- **Chapter 0 can span two files** and stops at a mid-file anchor (Pride and Prejudice). readsync has "content
  before the first navPoint is chapter 0"; this adds that it crosses files and that the anchor splits a file.
- **CFIs count in the reader's tree**: readsync counts elements as an HTML parser sees a file, but Grimmory's reader
  gives `application/xhtml+xml` files to an XML parser and only broken ones to the HTML parser. In 26 of 160 books
  that makes some of readsync's CFIs lead to another paragraph, or nowhere. [reader]
- **The end of a chapter**: readsync's CFI for a position after a file's last character is in the blank after the last
  paragraph, where the reader finds nothing to scroll to, so the book opens at the chapter's start. Grimmory uses the
  end of the last paragraph. It still reads readsync's CFIs of that kind, which can count more blank characters than
  the reader's tree has. [reader]
- **The `.po` offset isn't always the page's first character** (line spacing 12). readsync treats it as the
  first visible character.
- **MOBI chapter → `filepos` is off by one** where front matter precedes the first NCX entry: readsync's
  `resolve_mobi_chapter_filepos` takes `fileposes[chapter]`, but Moon+ chapter *n* is NCX entry *n−1*
  (Alice MOBI).
- **MOBI chapter order is the NCX tree flattened in document order**, not the INDX record order readsync's
  `mobi6_chapter_fileposes` returns (Alice AZW: 2 chapters apart).
- readsync adds the `.po` `offset` (rendered characters) to a byte `filepos`; it is characters, so that sum
  is only approximate.
- **`100%` without a decimal** at the end of a book.
- **Forced "Sync to cloud" can upload a stale position.**
- **Lost notes at a shared (chapter, split, position)**: new.
- **Note text** is read from its fixed slot and synced; readsync reads every note as empty (its writer always
  leaves the slot blank).
- Upgraded from readsync/decompiled to **[device]**: the split rule including the `>` fallback, the
  per-chunk offset reset and the `[n/N]` marker; NCX-ordinal chapter index; invisible characters and
  paragraph breaks counting one each.

## MOBI family

Test files: `TEST - Alices Adventures in Wonderland MOBI.mobi` is **MOBI6** (file version 6, no KF8 section);
`TEST - Alices Adventures in Wonderland AZW.azw` is a **joint MOBI6+KF8** file (`BOUNDARY` record, KF8 from
record 66, EXTH 121), from Project Gutenberg #19033. [file headers; fixtures `alice-mobi.json`,
`alice-azw.json`]

- **Same `.po` grammar, chapter list and offsets as EPUB.** Moon+ loads MOBI-family files through its EPUB code
  path (`Epub` over `MyZip_Mobi` / the native `MLoader`) [readsync, decompiled]. On the device: chapter starts
  are `{n}@0#0`, headings are at 0, `.po` is the page's first character, and the end of the book is `100%`.
  [device: alice-mobi `po-chapter1-start`, `A1`, `A4`, `po-end-of-book`]
- **`offset` is rendered characters, not bytes**: probes are 2–4 characters from a naive character count of
  the decoded text starting at the chapter's NCX `filepos`, while a byte count would be off by 2 for every
  curly quote or dash. [device: alice-mobi `A2`–`A5`]
- **Chapter 0 is the front matter before the first NCX entry** (listed under the book title), so Moon+
  chapter *n* is NCX entry *n−1* in MOBI6 Alice (chapter 1 = filepos 6177). [device: alice-mobi]
- **The chapter list is the NCX tree flattened in document order**, not the order of the compiled NCX
  (`INDX`) records. In the AZW, the copyright entry is the last INDX record but a child of "SAM'L GABRIEL
  SONS…", and Moon+ lists it 4th, so "I—DOWN THE RABBIT-HOLE" is chapter 5. [device: alice-azw
  `po-chapter-i-start`]
- **Images count** in MOBI text as in EPUB: the first line after an illustration is 3 characters further than a naive
  count. [device: alice-azw]
- **Moon+ doesn't add the cover to chapter 0.** It showed Alice AZW's cover there once, at `0@0#1`, but a highlight of the first word is
  at 1, right after the line break that the file libmobi makes starts with. [device: alice-azw `po-chapter0-start`, `Z0`]
- **Of a joint MOBI6+KF8 file, Moon+ reads the KF8 half.** Its native loader is the open-source library libmobi, set up
  with KF8 preferred. [disassembled: `libmloader.so`, the same file in 10.6 and 11.0] Moon+ 11.0 listed the chapters of the KF8 half of a file whose
  halves name them differently. [device, 2026-12-30] The fixture can't show it: in Alice AZW both halves give the same text in every chapter.
- **Moon+ reads what libmobi writes**: HTML files (KF8: one for each file of the book; MOBI6: a single one) and an NCX.
  The rules for EPUBs applied to them put every probe at exactly its captured offset. [device: `alice-azw`, `alice-mobi`]
- **MOBI books differ in three things** (`Epub.isMobi`): `<mbp:pagebreak/>` is taken out of chapters that are read by their
  ids; all chapters are read at once in books of up to 3 MB instead of 1 MB (with fewer than 60 chapters, and ids in the
  table of contents); and a file of the front matter isn't appended to a later chapter again (`checkChapterAdditionalText`).
  [decompiled: 10.8 `Epub.java`]
- **A book with a single chapter is cut at the targets of its own links** (`trySplitChapters`), if there are at least 3, in
  EPUBs as well. [decompiled: 10.8 `Epub.java`]
- How positions become CFIs, and what is still open: [mobi-decoding.md](mobi-decoding.md).

## PDF

Test file: `TEST - CS FOR DUMMIES.pdf` (338 pages, commercial, not committed). [fixture `cs-for-dummies-pdf.json`]

- **`page` is 0-based**: displayed page 1 → `0`, 4 → `3`, 23 → `22`, the last page 338 → `337`. [device:
  `po-page1`, `po-page4`, `po-page23`, `po-last-page`]
- **`percent` = (page + 1) / pages, truncated to one decimal**, not rounded: 1/338 = 0.296 → `0.2%`,
  4/338 = 1.18 → `1.1%`; the last page is `100%`. [device] EPUB percent truncates too [decompiled `T.getPercentStr`;
  device: ulysses, starts of chapters].
- **Text reflow doesn't change the format**: in reflow mode, page 24 was `…*23:7.1%`, with no in-page offset
  and no `|scroll` suffix. Reflow only has a button once PDF Options → "Text Reflow button on top bar" is on.
  [device: `po-reflow-page24`]
- The reader's status line shows the outline title and `page/pages` (1-based). [device]
- readsync gives Grimmory the page of the `.po`, counted from 0, as it is. Grimmory's `positionData` of a PDF counts from 1, so it opened the page before.
  The first sync corrects that (`MoonProgressService.isPageFromReadsync`).

### Highlights in a PDF

Probed on 2027-01-01 with Moon+ 11.0 and two PDFs: a copy of the one above, and a made-up one with columns, ligatures, hyphens, gaps and a
cropped page. Six more records come from a backup of the phone. `MoonPdfAnnotationFile` reads and writes the files, `MoonPdfHighlightService` syncs them.

**The file** is zlib-compressed like any `.an`, with another content: the number of pages, then the records, one after the other without line breaks:

`#A*#`page`#A1#`time`#A2#`start`#A3#`end`#A4#`color`#A5#`type`#A6#`note`#A7#`text`#A8#`bookmark`#A@#`

| Field | Meaning |
|---|---|
| number in front | pages of the PDF, not a length as readsync's notes say. Moon+ ignores the whole file if its own PDF has another number. [device; decompiled `PDFReader.pdfCreateNotesFromText`] |
| page | from 0 [device] |
| time | milliseconds, when the highlight was made or its note last edited [device] |
| start, end | characters on the page, from 0. **The end is the last character itself**, so the text has end − start + 1. [device: all 22 records] |
| color | ARGB as a signed number [device] |
| type | 0 highlight, 1 underline, 2 strikethrough, 3 squiggly [device: all four] |
| note | line breaks as they are. **Nothing is escaped**, so a note with `#A7#` in it breaks its record: Moon+ itself reads up to the first such tag. [decompiled] Moon+ takes such a note, and it is in the PDF as typed; no file with one was captured. [device] |
| text | with `\r\n` at line ends [device] |
| bookmark | the name of a bookmark, which has start, end, color and type 0 and no text [device] |

**A deleted highlight** is added behind the last record, in the 16 lines that an EPUB has (see "Deleted record"), with the start as chapter, the end as
split and the page as position. The time is that of the highlight, not of the deletion. [device] When the highlight was edited, or taken from a file, in
the same sitting, it is the one from before that: Moon+ writes a new time only into its database. [decompiled `BookDb.insertNote`; not tried] So a deletion that is older
than Moon+'s last record can still be of that highlight.

**What reaches the file**

- **New highlights, notes and edited notes do.** [device]
- **A new color for an existing highlight doesn't.** It is only changed in the PDF; the record keeps the old one. [device; decompiled
  `ActivityTxt.pdfDoHighlight2`]
- **What was done right before closing the book can be missing.** The last of five highlights was in the PDF but not in the file after the book was closed,
  and came with the next change. Leaving with the home button first uploaded everything. On closing, Moon+ asks a reader that is
  already finishing for the highlights, gets none, and forgets that there was something to upload. [device; decompiled `BookDb.exportNotesToText`,
  `T.isNull(Activity)`]
- **After a deletion, the file then has nothing but that deletion**, without the number of pages in front, although all other highlights are still in the PDF
  and in Moon+'s list: the deletions are added to the empty text, and that is long enough to be uploaded. The next change that is uploaded brings all of them
  back. So highlights that are missing in such a file weren't deleted. [device, 2027-01-01: 13 highlights were missing, and back after a note was edited and
  the book left with the home button; decompiled `Sync.uploadCloudNoteFile`, which leaves out only a text of 10 characters or less]
- A highlight that another app made in the PDF doesn't: the file comes from Moon+'s own database. [decompiled `BookDb.exportNotesToText`]
- No highlight goes over two pages: a selection belongs to one page. [decompiled `VSel`; not tried in a scrolling view]

**Moon+ writes every highlight into the PDF on the phone, too**, as an annotation with the note as its contents. The file there is no longer the one
that was downloaded. [device]

**What Moon+ takes from a file that something else wrote** [device, all of these; decompiled `PDFReader.pdfCreateNotesFromText`, `pdfUpdateNotesToFile`]

| In the file | In Moon+ |
|---|---|
| a new highlight, with note, color and type | taken, and drawn on the page. Moon+ gives it its own time |
| another note or color for a highlight it has (same page and start) | ignored |
| a `*DELETED*` record | ignored |
| a highlight that is missing | stays, and is in the next upload again |
| a new one with a time before the PDF file's last change on the phone | in the list and in later uploads, but **not drawn** |
| a new one around an existing one | in the list, but not drawn |

A highlight that Moon+ has in its list already is looked for in the PDF, too, when the file gives it a time after the PDF's last change: by its name there, then by its
place. If neither fits, it would be drawn once more. So whoever puts one back into the file should give it Moon+'s own time. [decompiled `pdfUpdateNotesToFile`,
`pdfHasAnnotFromPDFNote`; not tried] Taking a new one makes Moon+ upload its own file on closing. [decompiled `A.addNote`]

So from an `.an` Moon+ only ever adds. Opening a book once took new highlights twice, maybe from two downloads at the same time; the doubles were gone from the next upload.

**Moon+ keeps a PDF's highlights in two places that it doesn't compare.** The page shows the annotations in the PDF file; a tap on one shows the note from there. The
Bookmarks panel and the `.an` come from the database. When the PDF on the phone was replaced by one with a highlight removed, one in another color and one with another note,
the page showed all three changes, and opening the book didn't bring the old ones back. The next `.an` still had the removed highlight and the old note. [device]

**Moon+ can sync the PDF file itself**, with *Sync My Shelf (All book files)*, which is off by default. [decompiled `Sync.uploadShelfBooksToCloud`, `localFileIsNewer`,
`cloudFileIsNewer`, `ActivityMain.onResume`; the same in 11.0; not tried]

- It uploads every book file on the shelf that isn't in the cloud folder yet, next to `.Moon+`, so one level above the folder with the `.po` and `.an` files.
- Of a PDF, and only of a PDF, it also takes the cloud's copy: when that has another size and a later time than the phone's. It uploads the phone's when that has another size
  and is later. So the newer file wins as a whole, with everything in it.
- This happens on Moon+'s shelf: after a PDF was annotated, else when the shelf is opened an hour or more after the last time, or from its menu. Opening the book alone doesn't do it.

That makes the PDF file the only way to change or remove a highlight on the phone from outside. Grimmory does it with the download from its catalog, which has the highlights in it (`PdfCopy`). Moon+ writes a second download
over the first without asking, and draws what is in it. [device]

**Which highlight in the PDF is which one in the list**, Moon+ tells by the annotation's name (`/NM`), which is Java's `hashCode` of the text as a number, or by the characters under its rectangle. One that it
finds that way it doesn't draw again. To delete one from its list, it only goes by the rectangle. [decompiled `PDFReader.h0`, `W`, `d` in 11.0] That can miss: of two highlights made on the phone
and deleted on the page, one stayed in the list and in the next `.an`, without a `*DELETED*` record. It was on one line. Deleted in the Bookmarks panel, it got its record. Why it missed isn't known. [device, 2027-01-02]

**Moon+'s count of characters and PDFium's.** The text comes in the same order, also in columns and where lines were drawn from the bottom up.
They differ in this [device: 9 whole pages of the real PDF, 7 of the made-up one, 20 short highlights]:

| | Moon+ | PDFium of the server (pdfium4j 1.3.0) | PDFium of the reader (EmbedPDF 2.15.1) |
|---|---|---|---|
| hyphen at a line end | `-\r\n` | one character, U+0002 | the same |
| blank before a line end | kept | kept | dropped |
| several blanks, or a tab | kept | one | one |
| blanks between a hyphen and the line's end | kept | none | none |
| a gap behind a blank | one more blank if it is wider than 0.17 of the font's size (0.168 wasn't, 0.172 was), measured between where the blank ends and the next letter starts | one more blank, also for narrower ones | not compared |
| after a drop cap | no line end | a line end | the same |
| `ﬁ`, `ﬃ` as one character | one | spelled out | spelled out |

On a real page of 2,000 characters Moon+ was 5 to 16 ahead of the server. So **start and end aren't enough, but the text is**: without blanks and hyphens and with
ligatures spelled out, all 16 highlights made on the phone were found on their page. Of random passages of the real PDF, 42% of single words, 84% of two words and 95% of five
are on their page only once; taking the one nearest to the start, after 2 more for each hyphen before it, chose wrongly for 0.35% of single words and
none of the longer ones. (Computed, with up to 7 blanks more in Moon+.)

**Moon+ highlights by start and end alone**, whatever the text says, so a highlight from outside needs its exact numbers. `PdfPageText` works them out from PDFium's characters and the glyphs of the page's content, which PDFBox gives. It has every highlight that the phone made
right, but for three that it calls uncertain, as their gap is at the border. Of 20 words sent to pages not looked at before, the phone marked 19 to the letter; the other one was a mistake of the script that sent them, which `PdfPageText` doesn't make. When the start is a
blank, Moon+ leaves it out of the drawing. A page whose content PDFium has in another order has no certain numbers. All of this comes from two PDFs.

 pdfium4j gives each character's box (`PdfPage.extractTextWithBounds`), from which the rectangles of a highlight
follow. A page that is turned wasn't tried.
