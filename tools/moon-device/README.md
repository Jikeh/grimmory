# moon-device

Drives **Moon+ Reader on a real Android phone** for the Moon+ sync feature's device checks — the things
the in-JVM Moon+ emulator can't prove on its own (does Moon+ accept a position Grimmory wrote? does a
delete write a `*DELETED*` record?). It uses `adb` over wireless debugging and
[uiautomator2](https://github.com/openatx/uiautomator2), and reads results straight from Moon+'s Drive
sync folder with a service account, which the driver only reads with. Moon+ itself is never modified; the driver only operates
its UI and app lifecycle.

Recipes run from the repo root with `just device <recipe>`. Without `just`, run the same commands from
this folder: `uv run python moon_device.py <command> [args]`, `uv run python scenarios.py <name>`.

**Testing something with Moon+? Read [PLAYBOOK.md](PLAYBOOK.md) first.** It covers the working loop,
the traps from earlier sessions and the known Moon+ controls.

Verified with: Samsung Galaxy S25 (Android 17, 1080×2340), Moon+ Reader Pro 10.8 and 11.0.

**A new Moon+ version on the phone?** Decompile it and compare it with the last one: [DECOMPILE.md](DECOMPILE.md).

## One-time setup

1. `just device setup` — downloads Android platform-tools (`adb`) into `tools/moon-device/.tools/` (ignored)
   and installs the Python dependencies with uv.
2. Create `tools/moon-device/.env` (ignored):

   ```
   MOON_DEVICE_SERIAL=<phone IP:port from step 4>
   MOON_DRIVE_SA_JSON=<path to the service-account key file; never copy the key into the repo>
   MOON_DRIVE_FOLDER_ID=<Drive id of the folder Moon+ syncs to, shared with the service account: as Viewer for the driver, as Editor for the backend's tests on the phone>
   ```
3. On the phone: **Settings → Developer options → Wireless debugging → on**, then
   **Pair device with pairing code**. It shows an `IP:port` and a 6-digit code.
   `just device pair <IP:pairing-port> <code>`
4. `just device connect <IP:port>` — use the address on the main Wireless debugging screen (a different
   port from pairing). Put the same address in `MOON_DEVICE_SERIAL`.
5. `just device smoke` — reports the device and Moon+ version, opens Moon+, and saves captures. The first
   run installs uiautomator2's helper apps on the phone (`com.github.uiautomator*`); remove them any time
   with `just device uninstall-helper`.
6. In Moon+: sync to Google Drive must be **automatic** (with "Sync via cloud buttons on reader bar
   manually only" on, nothing is uploaded when a book is closed).

### Reconnecting

The wireless-debugging port changes when the phone reboots or wireless debugging is toggled. If adb
reports the device `offline` or missing, read the current address on the phone's Wireless debugging
screen, run `just device connect <IP:port>` and update `MOON_DEVICE_SERIAL`. Pair again only if the
computer was removed from the phone's paired devices.

### Before a run

The phone must be on and **unlocked** (the driver wakes it and refuses a locked phone), Moon+ installed
and signed in to Drive sync, and nobody using it: the driver taps on the screen. Set its screen timeout to 10 minutes and turn on Do Not
Disturb, and set both back afterwards (`PLAYBOOK.md`, "Hard rules"): a notification that pops up catches the driver's taps.

## Safety: test books only

On the phone, Moon+ uploads to its real Drive sync folder, so device runs only ever touch **test books**:
the allowlist `test_books.txt`, or for one run another list of copies that `MOON_TEST_BOOKS` names (all names start with `TEST - `, or the driver refuses the whole list; the same names as the files in Grimmory's
TEST library, see `tools/grimmory-api/README.md`). Pride and Prejudice was renamed from
`TEST - Pride  Prejudice.epub` (double space) to `TEST - Pride Prejudice.epub` because Grimmory collapses
repeated spaces in file names; the device fixtures and Drive files captured before that keep the old name. The driver refuses any book not on the list before connecting to the
phone or Drive (`just device test` checks this offline). In-reader commands also refuse to act unless the
reader in front is the one `open` started for that same book (the driver records the reader's activity
instance in `captures/reader-state.json`), and `open` refuses to leave a reader it didn't open. The driver
never writes to Drive (read-only scope; the backend's tests do, see below), never changes Moon+ settings, and never deletes files on the phone.

Local copies of the test books live in `C:\Users\Eddy\Downloads\moon-an-samples\` (not in the repo; one is
a commercial book). `just device push-test-books '<folder>'` copies them to
`/storage/emulated/0/Books/MoonReader/TEST/` on the phone.

## Spare files

`just device make-spares <folder> [count]` makes the files that Moon+ has to upload before Grimmory can start books in it, or make highlight files. It
doesn't touch the phone. The rest of the steps: "Spare files" in `docs/moon-sync/switches-guide.md`.

## Commands

Every command prints one JSON object and exits 0 on success, 1 on failure:

```json
{"ok": true, "command": "open", "book": "...", "status": "Chapter 2 (1/3)", "chapter": "Chapter 2",
 "page": 1, "pages": 3, "percent": "0.7%", "steps": ["captures/...-open"]}
{"ok": false, "command": "edit-note", "error": "DriverError: no highlight at (400, 618) ...",
 "steps": [...], "failure_capture": "captures/...-FAIL-edit-note"}
```

`steps` lists the captures saved along the way (`<stem>.png` screenshot + `<stem>.xml` UI dump);
a failure adds `failure_capture`, the screen at the moment it failed. Reader commands that can read it
also report the position from Moon+'s status line (`status`, `chapter`, `page`/`pages` within the
chapter, `percent`).

Names follow the Moon+ emulator's actions, and the backend's `DeviceMoonReader` maps them 1:1 (see
[The backend's scenarios on the phone](#the-backends-scenarios-on-the-phone)).
Run them with `just device run <command> [args]` (or `uv run python moon_device.py ...`).

| Command | Emulator action | What it does |
|---|---|---|
| `smoke` | — | device, Android and Moon+ version; opens Moon+ |
| `dump [name]` | — | capture whatever is on screen |
| `ui [name]` | — | capture, plus the foreground activity and a compact widget list (id, text, bounds) |
| `position` | report position | the reader's status line |
| `open <book>` | open book / sync down (normal) | opens the book via Moon+'s file intent; Moon+ downloads the cloud position/notes and clears its deleted-notes list |
| `close` | sync up | leaves the reader; Moon+ uploads the `.po` (and the `.an` when notes changed) |
| `force-stop` | — | `am force-stop` Moon+ |
| `restart <book>` | restart app | force-stop, then `open` |
| `read-to <book> <chapter> [pages] [page of a PDF's chapter]` | read to a position | chapter list → chapter start, then turn `pages` pages; the page finds a chapter in a long list, and `pages` can be 0 |
| `turn <book> [pages] [next\|prev]` | turn pages | tap the right (next) or left (prev) edge `pages` times; reports the new position |
| `select <book> x1 y1 x2 y2` | — | select text (see Calibration); leaves Moon+'s selection bar open |
| `add-highlight <book> x1 y1 x2 y2 [note]` | add highlight | select → Highlight → OK (Moon+'s current style); optional note |
| `edit-note <book> x y <note>` | edit highlight | tap the highlight at (x, y) → Note → replace the text → OK; reports `old_note` |
| `change-color <book> x y [preset]` | change a highlight's color | tap the highlight at (x, y) → one of the 5 colors in the lower row of Moon+'s bar (2). Needs an `add-highlight` at most an hour before, which looks whether Moon+ would make the color its default; if so, it refuses |
| `delete-highlight <book> x y trash\|note-popup` | delete highlight | trash-bin icon in the highlight bar, or Note → Delete |
| `delete-listed <book> <text>` | delete highlight | Bookmarks panel → every entry whose text contains `text` → ⋮ → Delete (no confirmation in Moon+); reports what it deleted |
| `add-bookmark <book> [name]` | add bookmark | Bookmarks → ADD NEW BOOKMARK at the current page; default name is Moon+'s |
| `sync-up <book>` | sync up | reader bar "Sync to cloud" (forced position upload) |
| `sync-down <book> forced\|normal` | sync down | forced: reader bar "Sync from cloud"; normal: close + open. Reports `prompt` if the jump prompt shows |
| `prompt <book> [timeout]` | is the prompt shown | whether the jump prompt shows or comes up within `timeout` seconds (12), without answering it |
| `answer-prompt <book> ok\|cancel [timeout]` | answer the prompt | answers "There is a new reading position in your Google Drive, sync with it?" |
| `pause <book>` | pause | leaves Moon+ for the home screen with the book open; Moon+ uploads as on closing |
| `resume <book>` | resume | comes back to it; Moon+ downloads as on opening |
| `serve-for <program> [args]` | — | runs a program that can send these commands over HTTP; for the backend's tests |
| `fetch <book>` | — | Drive `.po` and `.an` (decompressed text), with modified time and md5; raw files saved in `captures/` |

### Scenarios

`just device scenario deletes` (`scenarios.py`) reproduces the manual samples steps 12–13 and checks
every result in Drive (about 5 minutes):

1. highlight + note, close → the `.an` has it with the calibrated text;
2. reopen, delete via the trash-bin icon, close, fetch → a 16-line `*DELETED*` record;
3. highlight + note again, close → reopening cleared step 2's record;
4. reopen, delete via the note popup's Delete, close, fetch → a `*DELETED*` record;
5. reopen, highlight, close → the record is gone and the new highlight is there;
6. tidy up: delete that highlight.

## The backend's scenarios on the phone

The backend's Moon+ tests can use the phone instead of their emulated Moon+. They run in Docker, so `serve-for` passes their
commands on: it listens on this computer only, for as long as the tests run, and wants a token that it makes for them. They
read and write Moon+'s Drive folder themselves, with the key of `.env`, but only the `.po` and `.an` files of the books in
`test_books.txt` (or the list in `MOON_TEST_BOOKS`), and of those they only write the `.po`,
and in the highlight scenarios and the checks of notes the `.an` of `TEST - Pride Prejudice.epub`, or in the scenarios that of the book that you name (`TestBooksStore`): one of the two Alices, or a copy. The key needs **Editor** rights on the folder for that.

```
export MOON_PHONE_BOOKS=<folder with the test books>
just api test-moon-phone-checks                    # does Moon+ ask, and take and lose notes, as the emulator does? about 30 minutes
just api test-moon-phone-highlights                # highlighting on the phone and in a test Grimmory, and what the other one gets of it, about 80 minutes; 'aHighlight*Delet*' for those with deletions, about 45
just api test-moon-phone-highlights '*' 'TEST - Alices Adventures in Wonderland MOBI.mobi'   # the same with MOBI6; with AZW3: '... AZW.azw'
just api test-moon-phone                           # reading by turns on the phone and in a test Grimmory, about 30 minutes
just api test-moon-phone '' theReaderAsksAndJumps      # one of them
just api test-moon-phone 'TEST - Alices Adventures in Wonderland MOBI.mobi|TEST - Alices Adventures in Wonderland AZW.azw'   # with MOBI6 and AZW3
just api test-moon-phone 'TEST - CS FOR DUMMIES.pdf'                        # with a PDF
```

Close every book in Moon+ first, also one behind another app; the driver refuses to run over one that isn't its own. The
Grimmory in these tests is their own, with an empty database; your running one isn't involved. When a test fails, its message
names the capture of the phone's screen. The phone stays where the last test left it.

`aBookStartedHereGoesOnOnAPhoneThatNeverHadItOpen` is skipped for a book that has a `.po` already, so for most of the list. The phone can have had the book open
before. To play it with one that it never had open, copy an EPUB under a new name that starts with `TEST - `, put that name in `test_books.txt`, copy the book to the phone
(`push-test-books`), and name it: `just api test-moon-phone '<file name>' aBookStartedHere*`. It uses up one spare file.

It is the same with `aBookThatThePhoneDownloadedFromTheCatalogGoesOnThere`, the scenario of a book from Grimmory's OPDS catalog. To play it with a real
download: give a book of the TEST library a title that starts with `TEST - ` and that no download had yet, download it in Moon+ without opening it, and
put the title back. Moon+ saves it in `eBooks/MoonReader`, where `open` finds it, too. Put the name that it has there in `test_books.txt`, and a copy of the
book under that name in `MOON_PHONE_BOOKS`.

`aBookThatIsDownloadedAfterItWasReadHereGoesOnThere` and `aDownloadGoesOnWhereAnOlderCopyOnThePhoneWasRead` need the book twice on the phone and in the list: as `TEST - Name.epub`,
which stands for the download, and as `TEST - Name (1922).epub`, the older copy, which is what the file is called in the test's Grimmory. Neither may have a `.po`. Name the first one, and play one at a time, as each leaves a `.po` that has the others skipped:

```sh
just api test-moon-phone 'TEST - Name.epub' aBookThatIsDownloadedAfterItWasReadHereGoesOnThere   # uses up one spare file
just api test-moon-phone 'TEST - Name.epub' aDownloadGoesOnWhereAnOlderCopyOnThePhoneWasRead     # none
```

Delete `TEST - Name.epub.po` in Google Drive in between, and wait 10 minutes.

`highlightsAreInABookThatThePhoneNeverHadOpen` needs a copy, too: Grimmory makes the highlight file of a book that the phone never had open. Here it has to be one of
`TEST - Pride Prejudice.epub` or of an Alice, byte for byte, as the driver only knows the places of sentences in those; any other is refused.
`just api test-moon-phone-highlights highlightsAreInABookThatThePhoneNeverHadOpen '<file name>'` plays it. It uses up one spare file, and writes the `.an` of the copy. With the usual
book it is skipped.

`TEST - Rendering rules.epub` is made by `make_rendering_book.py`; its copy in the repo is
`backend/src/test/resources/moonsync/device/rendering-rules.epub`.

### Random places on the phone

`just api test-moon-phone-places` shows whether Moon+ has the text and the places that Grimmory counts with, in books of your choice: it goes to random
places, highlights there and compares what Moon+ writes down. It leaves highlights and reading positions, so it takes copies, which aren't on
`test_books.txt` for good:

1. Copy books into a folder under names that start with `TEST - `, and write these names into a file, one per line.
2. Copy that folder's books to `/storage/emulated/0/Books/MoonReader/TEST/` on the phone.
3. `export MOON_TEST_BOOKS=<the file> MOON_PHONE_BOOKS=<the folder>` and run `just api test-moon-phone-places '<name>|<name>'`. The driver and the backend's
   tests then only touch the books in that file, and refuse a list with a name that doesn't start with `TEST - `. Moon+ makes the `.po` and `.an`
   files itself.
   It can be stopped at any time, and goes on where it was when you run it again: what it found is in the report at once (`build/reports/moon-random/phone.txt`,
   in the backend's Docker volume), and what is in there isn't done again. More `MOON_PHONE_PLACES`, or another `MOON_RANDOM_SEED`, add to it. A place that was
   wrong stays so in the report; `MOON_PHONE_AGAIN=1` goes to the same one again, as after a fix, and
   `MOON_PHONE_CFI` to a place of your choice in the one book that you name. After stopping it, put the phone's settings back (PLAYBOOK.md, 2).
4. Afterwards **show the user the list and ask** before anything is deleted: the copies on the phone, and their `.po` and `.an` files in Moon+'s Drive folder.
   Delete exactly the names in your file. Not with `remove-test-books`: that deletes the test books that stay, too.

## Calibration

The page described here is that of `TEST - Pride Prejudice.epub`, which `scenarios.py` uses, too. Those of the two Alices are in `DeviceMoonReader`: the first page of chapter 1 in the MOBI6 book, and
of chapter VIII in the AZW3. They were measured on 2026-12-31.

Book text is drawn by Moon+'s own view (`MRTextView`), so words are not in the UI tree: selections use
screen coordinates on a fixed page. Menus, dialogs and buttons are normal widgets and are found by
resource id or text.

- **Book / page:** `TEST - Pride Prejudice.epub`, **Chapter 2, page 1 of 3** (`read-to <book> "Chapter 2"`).
- **Layout:** Moon+'s current font and size on the S25 (1080×2340), status line on. Line *n* of the page has
  its text centre at **y = 247 + 53·(n − 1)**.
- **Calibrated selections** (in `scenarios.py`):
  - line 8, `(110, 618) → (687, 618)` = `I hope Mr. Bingley will like it, Lizzy.` (Moon+ chapter 2, offset 396, length 39)
  - line 27, `(110, 1624) → (450, 1624)` = `To-morrow fortnight.` (offset 1346)
- **How selection works:** a long-press at (x1, y1) selects the word under it; the driver then drags the end
  handle so the selection ends at the **character boundary nearest (x2, y2)**. It sends every move of the finger by itself: the last one of a swipe can fall short of the end, which cost a character about every third time. Aim x2 at the right edge of
  the last character's ink: its centre drops the character, the gap after it can pick up the next one.
- **Recording new coordinates:** go to the page, `just device dump <name>`, open the PNG and read the pixel
  coordinates (or measure glyph edges from the screenshot), then check with `select` and `dump`, and
  confirm with `add-highlight` + `close` + `fetch` (the `.an` holds the selected text). Any change of font,
  size, margins, theme or screen invalidates the coordinates.

## Limits and Moon+ quirks

- **Coordinates and timing.** Selections depend on the calibration above. Steps wait for widgets to appear
  and stop moving before tapping, and `fetch` after `close` should wait ~8 s for Moon+'s background upload.
- **Dictionary on long-press.** On this phone a long-press also opens a dictionary app (a user setting);
  the driver presses Back to close it and keeps the selection.
- **Reader bar buttons** have no ids or labels and are user-customisable. Sync up/down long-press the last /
  third-last button and continue only if Moon+'s "Sync to cloud" / "Sync from cloud" menu appears;
  otherwise they fail. Set `MOON_SYNC_UP_BUTTON` / `MOON_SYNC_DOWN_BUTTON` (negative index from the end)
  after rearranging the bar.
- **Back after a jump** (chapter list, prompt) first shows a "back to <previous place> / Exit" menu;
  `close` taps Exit.
- **Android 17:** uiautomator2's device-info and current-app calls fail or are wrong, and its click RPC
  sometimes drops the connection, so the driver reads state through `dumpsys` and sends input with
  `adb shell input`. Screenshots, UI dumps and `set_text` go through uiautomator2 (with retries).
- **Book identity.** dumpsys does not show which file the reader has open; the driver relies on the reader
  instance recorded by `open` (switching books inside Moon+ by hand keeps the same instance — don't).
- **Observed Moon+ 10.8 behaviour:** a forced "Sync from cloud" shows the jump prompt for a cloud `.po`
  carrying this phone's own device id; deletes write `*DELETED*` records only until the book is next
  opened; when no notes remain, the uploaded `.an` is just the `*DELETED*` records with no header;
  bookmark records carry the file name as the book title, highlights the EPUB title.

## Test books on the phone and cleaning up

Test books live in `/storage/emulated/0/Books/MoonReader/TEST/`. At the end (ticket 23):

1. `just device list-test-books`, and when the list is right, `just device remove-test-books` — deletes what has a name that starts with `TEST - `: the
   books in `TEST`, those that Moon+ downloaded from a catalog (`eBooks/MoonReader`), and Moon+'s covers and copies of them (`.MoonReader`).
2. In Moon+: remove the test books from the Recent list / shelf (long-press → remove) so they don't linger in history.
3. In the Moon+ Drive sync folder: delete `TEST - *.po` and `TEST - *.an` (only files whose names start with `TEST - `).
4. `just device uninstall-helper` — removes uiautomator2's helper apps.
5. Optionally turn off Wireless debugging and remove the paired computer on the phone.
