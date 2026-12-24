# Moon+ emulator: what to check on a real phone

The sync tests run against an emulated Moon+ (`EmulatedMoonReader` in the backend's tests). Its rules come from the
decompiled Moon+ 10.8 (11.0 is the same) and from device runs; `EmulatedMoonReaderTest` names the source of each. This
list holds the rules that no device run has settled, most important first, and a few seen once that are worth repeating
([device]). The [switches guide](switches-guide.md) says what each setting does.

Use only the test books (`tools/moon-device/test_books.txt`), with Moon+'s sync set to automatic. "Write a `.po`"
means having Grimmory push, or uploading a new version of the same file in Drive by hand ("Manage versions"); the device
driver never writes to Drive. Don't delete the file and upload another: Moon+ may go on using the deleted one,
by its Drive file id, until it hasn't used it for 10 minutes (`Gdrive.getGdriveFile`).

Runs dated 2026-12-23 were on Moon+ 11.0; earlier device runs were on 10.8.

## 1. Device id: does Moon+ take a position that carries its own id?

**Settled on 2026-12-23, on Moon+ 11.0: no.** All four matched the emulator (Pride and Prejudice, phone in chapter 2). So the switch "Moon+
device ID for written positions" defaults to Grimmory's own id: a position with a borrowed id is ignored until the user
presses "Sync from cloud".

- **Emulator:** an automatic download (opening the book, coming back to Moon+) ignores a position with this phone's own
  id; "Sync from cloud" doesn't (`Sync.notifyNewCloudPosition`). The setting `ignoreOwnDeviceId` turns the rule off.
- **Not explained:** positions written by readsync with the phone's id have been applied in practice.
- **Known:** "Sync from cloud" asks about a position with the phone's own id [device].

| # | Do | The emulator says | On the phone |
|---|---|---|---|
| 1a | Close the book. Write a `.po` with the **phone's own** id, two chapters further on. Open the book. | nothing happens | same |
| 1b | The same with **another** numeric id. | Moon+ asks; OK jumps there | asks on opening; OK jumped there (after "Sync from cloud") |
| 1c | With the book open, switch to another app. Write a `.po` with the **phone's own** id. Switch back. | nothing happens | same |
| 1d | The same with **another** id. | Moon+ asks | same |

For 1c and 1d the files of 1a and 1b were still in Drive when the book was left and opened again; nothing new was written
while away.

## 2. When Moon+ asks to jump

| # | Do | The emulator says | Source |
|---|---|---|---|
| 2a | Write a position 60 characters further on in the same chapter (another id). Open. | doesn't ask | `ActivityTxt.showHintForCloudPositionSync` |
| 2b | 200 characters further on. | asks | same |
| 2c | The same offset in the next chapter. | asks | same |
| 2d | PDF: the next page. | asks | same |
| 2e | `…*0@0#0:0.0%` while the phone is in chapter 2. | doesn't ask and stays in chapter 2 | same |
| 2f | EPUB: while it asks, force-stop Moon+ and open the book again. | opens at the cloud's position without asking | `Sync.notifyNewCloudPosition` saves it first; [device, 2026-12-23] |
| 2g | PDF: the same. | opens at the phone's own page and asks again | `ActivityTxt.pdfLoadLastPositionHandler` |

## 3. When Moon+ uploads

| # | Do | The emulator says | Source |
|---|---|---|---|
| 3a | Close, open and close without moving, within 5 minutes. | the `.po` isn't written again | `Sync.uploadCloudPositionFile`; [device] |
| 3b | The same, more than 5 minutes after the last upload. | it **is** written again: new modified time, same content | same; [device, 2026-12-23] |
| 3c | Force-stop Moon+, open and close without moving, within 5 minutes. | it is written again | `Sync.lastUploadedText` isn't kept; [device, 2026-12-23] |
| 3d | A book with notes, more than 10 minutes after Moon+ last synced it (it remembers Drive's file ids that long): delete its `.po` in Drive, open and close without a note change. | both files are written | `Sync.dealDownloadedCloudPosition` |
| 3e | Close at a page. Within 5 minutes, write another position, open, answer Cancel, close. | the `.po` keeps the other position | the 5-minute rule doesn't look at the cloud |

## 4. Notes

| # | Do | The emulator says | Source |
|---|---|---|---|
| 4a | Highlight with a two-line note, close, open, delete it, switch to another app and back, change another note, close. | the `.an` has a live record at that place with length 0, the note's first line as note and its second line as text | `BookDb.deletedNotesToText`, `importNotesFromText` |
| 4b | Write an `.an` whose first line is 100,001 bytes off the book's size. Open. | nothing is imported | `BookDb.importNotesFromText` |
| 4c | Write an `.an` without one of the phone's highlights. Open. | the highlight stays | same |
| 4d | Bookmarks → ADD NEW BOOKMARK on a page that has a bookmark. Switch to another app and back. | the new one replaces the old one, and is gone after the switch; the `.an` has the new one live and the old one's `*DELETED*` record | `ActivityTxt.createBookmark`, `BookDb.importNotesFromText` |
| 4e | Write an `.an` with only `*DELETED*` records and no header. Open. | nothing is deleted | `BookDb.importNotesFromText` |

## 5. Display

| # | Do | The emulator says | Source |
|---|---|---|---|
| 5a | EPUB, with page numbers for the whole book off (with them on, Moon+ writes whole, rounded percents, which the emulator doesn't do): close on a few pages, and work out each percent as characters before the page / characters in the book. Moon+'s status line is no help, it is cut the same way. | the percent is cut to one decimal, not rounded | `T.getPercentStr`; [device] for PDF, and for EPUB at the starts of chapters (Ulysses: 32.65% is `32.6%`) |
| 5b | WebView mode: read on within a chapter, close. | the `.po` ends in `\|` and the scroll offset, and its text offset is the chapter's start | `ActivityTxt.saveLastPostion`; never seen on a device |
| 5c | WebView mode: write a position in another chapter ending in `\|3000` (another id). Open, answer OK, close. | the chapter shows from its top, and the `.po` ends in `\|0` | `ActivityTxt.showInWebView`; never seen on a device |

## 6. MOBI books

Not the emulator's rules, but what [mobi-decoding.md](mobi-decoding.md) says of Moon+ without a phone having shown it.

| # | Do | Expected | Source |
|---|---|---|---|
| 6a | Open a joint MOBI6+KF8 file whose halves have different chapter lists, and look at Moon+'s list. | the KF8 half's chapters | libmobi's default; [disassembled] |
| 6b | Alice AZW: highlight the first words after the cover in chapter 0, close, and read the offset in the `.an`. | unknown: 1 if Moon+ doesn't add the cover, more if it does | [device: alice-azw `po-chapter0-start`] fits both |
