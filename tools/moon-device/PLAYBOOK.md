# Testing with Moon+ on the phone: playbook

How to check something against the real Moon+ app, written from the first working session (ticket 00).
`README.md` is the reference: setup, the command table, calibration and limits. This file covers how to
work and what went wrong last time. Moon+ facts found on the device are in the spec's "Device findings"
section (`.scratch/moon-sync/spec.md`).

## 1. Before touching the phone

1. **Tell the user** you are about to operate the phone and roughly for how long (a full scenario takes
   about 5 minutes). They may be using it. If `ui` shows a book you didn't open, they are reading: stop
   and ask. Ask only when everything on the computer is ready to start.
2. **The moment they say yes, before anything else: connect (3.), and set the screen timeout and Do Not Disturb** (section 2).
   Otherwise the phone locks after 30 seconds, and the user has to stand there and keep the screen on. No build, test or other
   preparation comes in between (the user on 2026-12-28). Set both back when you are done.
3. **Connection:** `.tools/platform-tools/adb.exe devices -l`. If the device is `offline` or missing,
   `adb connect <IP:port>`. If the port changed or pairing was lost, ask the user for the address on
   Settings → Developer options → Wireless debugging (and a pairing code if needed). Never guess a port.
   The port changes every session: when `adb devices -l` lists the phone under its mDNS name
   (`adb-<serial>._adb-tls-connect._tcp`), use that, `export MOON_DEVICE_SERIAL=<that name>` (a real
   environment variable wins over `.env`).
4. **Look before acting:** `uv run python moon_device.py ui`. It saves captures and lists the widgets
   plus the foreground activity. Read the PNG too, since book text isn't in the widget list. The last
   session may have left a popup or selection open.
5. Run everything from `tools/moon-device/`: `uv run python moon_device.py <command> …` and
   `uv run python scenarios.py <name>`, or `just device …`. The shell's working directory can reset between calls, so `cd` explicitly.

## 2. Hard rules

- **Test books only** (`test_books.txt`, or a list of copies made for one run: README, "Random places on the phone"). Moon+ uploads to the user's real Drive folder. Every new command
  calls `require_test_book` / `require_reader` first and is listed in `BOOK_COMMANDS` and in
  `test_safety.py`'s `ARGS`. The driver never writes to Drive; the backend's tests write
  the `.po` files of test books (README, "The backend's scenarios on the phone"), which needs the user's OK. The highlight
  scenarios and the checks of notes (`PhoneMoonNoteFidelityTest`) also write the `.an` of `TEST - Pride Prejudice.epub`: the user allowed that file on 2026-12-28, those of the two
  Alices on 2026-12-31, for the highlight scenarios, and no other without asking. `test-moon-phone-highlights` takes the name of a copy of one of the three as well, and then writes the `.an` of the copy: ask the user for that copy first.
- **Screen timeout: 10 minutes while you work, 30 seconds after.** The user asked for this on 2026-12-26, for every session: the
  phone locks after 30 seconds, and only the user can unlock it. First `adb shell settings put system screen_off_timeout 600000`,
  and at the end, also when something failed, the same with `30000`.
- **Do Not Disturb: on while you work, then as it was.** The user asked for this on 2026-12-27, for every session: a notification that pops
  up over Moon+ catches the driver's taps, a swipe opens the notification shade with it, and the captures then show private messages.
  First note what `adb shell settings get global zen_mode` says, then `adb shell cmd notification set_dnd alarms` (alarms still go off).
  At the end, also when something failed, set back what it was: `set_dnd off` for 0, `priority` for 1, `none` for 2, `alarms` for 3.
- **Don't change other Moon+ or phone settings** than these two. Highlight-style, bookmark and note dialogs contain settings
  checkboxes and style radios. Only press OK on a dialog whose effect you know; to back out of an
  unknown or mis-tapped dialog, press **Cancel**, never OK. (Last session a mis-timed tap selected
  "Squiggly" in the highlight-style dialog; Cancel kept the user's style.)
- **Don't delete or uninstall anything on the phone.** Keep a list of what you leave
  behind (since the cleanup of 2026-12-30 only the books of `test_books.txt` and uiautomator2's helper apps). The one exception: copies of books that you put there yourself, by name from the list you kept
  of them, once the user has seen that list and said yes. `just device list-test-books` also shows Moon+'s covers and unpacked copies of them. Never with `remove-test-books`, which takes the permanent test books, too.

## 3. The loop that works

1. `open <book>`, then `read-to <book> "Chapter 2"` puts you on the calibrated page. `open` returns
   to wherever the book was left, so check `chapter`/`page` in its result.
2. Act with the driver commands. Each result lists `steps` (captures). On failure, read
   `failure_capture` (PNG + XML) before retrying.
3. `close`, wait **~8 s**, then `fetch <book>`, and assert on the decompressed `.an` / `.po` text.
   Split `.an` records on `#` lines; `scenarios.py` has `records()` / `deleted()` / `live_notes()`.
   Fields after `#`: 0 id, 1 title, 2 path, 3 lowercase path, 4 chapter, 5 split, 6 position,
   7 length, 8 colour, 9 time, 10 bookmark, 11 note, 12 original text, 13–15 style flags. Deleted
   records have no original text: 0–3 are `0`, 12–14 are the flags and 15 is `*DELETED*`.
4. For a repeatable check, add a scenario to `scenarios.py` (pattern: `Run.do` + `Run.check`, unique note
   text per run such as a timestamp, tidy up at the end) rather than running commands by hand.

## 4. Timing and ordering traps

- **Reopening the book clears Moon+'s deleted-notes list.** To see a `*DELETED*` record: delete, `close`,
  `fetch`, and only then reopen.
- **The `.an` uploads only after a note change; the `.po` only when the position changed** (or on a
  forced `sync-up`). If a fetch shows an old `modifiedTime`, nothing was uploaded; that isn't a failure
  of your action.
- **To get the jump prompt** without writing to Drive: move the local position away from the cloud one
  (`read-to <book> "Chapter 2" 2` turns 2 pages), then `sync-down <book> forced`, then
  `answer-prompt <book> ok|cancel`. Opening the book asks too, but only about a
  position of another device; see the backend's scenarios.
- **After a `force-stop` with a book open, Moon+ starts on its shelf once** instead of opening the book (its protection
  against a book that crashes it), and a shelf that is already open ignores the request. `open` notices, leaves the shelf
  and asks again; it takes 20 seconds longer then.
- Dialogs slide in. Tap only once a widget's bounds are stable (`Phone.tap_node` does this). Raw taps
  on remembered coordinates during an animation hit whatever is underneath.
- **Capture `.po` with `close`, not `sync-up`.** Right after a chapter-list jump or a backward page turn,
  "Sync to cloud" uploaded a stale position (the old chapter's start); closing uploaded the real one.
- **Every long-press syncs.** The dictionary app that opens on a long-press pauses Moon+, which uploads
  (the user sees sync toasts) and, on resume, downloads and imports the cloud `.an`. Expect intermediate
  uploads between your own `close`s.
- **Don't re-create a note where one was just deleted.** While the cloud `.an` still holds a `*DELETED*`
  record for a (chapter, split, position), a new highlight there disappears on the next resume, and a
  highlight at the same position as a bookmark wiped both. Reopen the book and make some other note change,
  then `close`, so the cloud file drops the record; only then re-create it.
- **Rotating the phone recreates the reader**, so in-reader commands refuse it (`require_reader`). After
  checking on a capture that it is still the same test book, save the new instance with
  `save_reader_state(book, Phone().reader_token())`, or close it on the phone and `open` it again.
- **The status line's page numbers are estimates** across chunks of a split chapter and in merged
  chapters; read positions from the `.po`.

## 5. Selecting text

- Text isn't in the UI tree (Moon+ draws it in `MRTextView`). Select by coordinates on the calibrated page
  (README "Calibration": line *n* at y = 247 + 53·(n−1)).
- A long-press selects the word; the driver then drags the end handle (`dot2`) to (x2, y2). The end snaps
  to the **character boundary nearest x2**. Aim at the right edge of the last character's ink: its centre
  drops it, and the gap after it can pick up the next character (this happened with a closing quote). Where that changes is
  halfway between the two boundaries: stay a few pixels away from there. `Phone.drag_exactly` lets go at the very
  pixel; a swipe (`Phone.drag`) can end up to 10 pixels short, so don't select text with it.
- Word boundaries: a long-press stops at a curly apostrophe ("I’m" → "m"), an em dash and a hyphen
  ("To-morrow" → "morrow"). Start on a word without them, or accept the shorter text (the `.an` records
  exactly what was selected).
- Page turns tap the bottom-right strip below the text (`PAGE_TURN_TAP`), since a tap on the page's side
  can land on a highlight and open its style bar. In landscape that point is off-screen: tap (2200, 1035).
- To delete probes, `delete-listed <book> <text>` works from the Bookmarks panel without coordinates. When
  it can't find an entry (a long list, entries off-screen), ask the user to delete it by hand: ⋮ → Delete.
- A long-press also opens the user's dictionary app (a Moon+ setting; leave it). The driver closes it
  with Back and the selection survives.
- **In a PDF** the same bar and dialogs come up. Three things differ: tapping a highlight with a note shows the note in a bubble first (tap that for the
  bar); after a highlight was tapped, the next tap only lets go of it, and turns no page; and what was highlighted last isn't uploaded on `close`, so `pause`
  first. `show_bars` taps the middle of the page, and hits a highlight there.
- To find coordinates for new text: take a `ui` capture, then measure glyph edges on a line from the PNG:

  ```python
  from PIL import Image  # Pillow comes with uiautomator2
  im = Image.open("captures/<stem>.png").convert("L"); y0 = 618
  ink = [x for x in range(1080) if any(im.getpixel((x, y)) > 150 for y in range(y0 - 22, y0 + 22))]
  ```

  Light text on a dark theme: runs of `ink` x values are glyphs. Confirm with `select` + `ui`, then with
  `add-highlight` + `close` + `fetch` (field 12 is the selected text).

## 6. Finding Moon+ controls

Prefer resource ids, then text; use coordinates only for book text. Known controls (Moon+ 10.8; 11.0 still has all these ids):

| Where | Controls |
|---|---|
| Selection / highlight bar | `hb0` Copy, `hb1` Highlight, `hb2` Note, `hb3` Dict., `penIv` trash bin (only on an existing highlight), handles `dot1` / `dot2`; `colorTemplate`: one view with two rows of five, above the styles (tapping one **changes the user's style**) and share, below the 5 colors |
| Highlight style dialog | `radioButton1..4` styles, `okB` / `cancelB` |
| Note editor (`PrefEditNote`) | `noteEt`, `okB`, `cancelB`, `thirdB` Delete (existing notes only) |
| Reader bars (tap page centre) | `menuB` (⋮) → "More Operations..." → "Chapters in book" / "Bookmarks"; `buttonsLay` = bottom icons (no ids) |
| Chapter list | `chListView01`, entries `chapter_list_tv` (current one ends in " √") |
| Bookmarks | `bmAddButton` → dialog `noteEt` (name), `android:id/button1` OK |
| Jump prompt | `android:id/message` "There is a new reading position…", `button1` OK, `button2` Cancel |
| Status line | `statusMiddle` "Chapter 2 (1/3)", `statusRight` "0.7%" |

- The bottom-bar icons are unlabelled and the user can rearrange them. Sync from cloud is third from
  the end and sync to cloud is last. Long-pressing either shows a menu titled with its name; the
  driver checks that title before tapping.
- After any jump, Back first shows "back to <previous place> / Exit"; `close` taps Exit.
- The decompiled source helps map behaviour to ids: layouts in
  `C:\Users\Eddy\Downloads\moonreadersource\11.0\resources\res\layout\` (e.g. `pref_edit_note.xml`),
  handlers in `ActivityTxt.java` (easier to read in 10.8: 11.0 is obfuscated, see `DECOMPILE.md`).
  Explore on the phone to confirm, since the user's settings change what shows.

## 7. Tooling quirks (Android 17, Windows)

- uiautomator2's `d.info`, `app_info` and `app_current()` fail or lie: use `dumpsys` (`Phone.foreground`,
  `reader_token`, `moon_version`). Its click RPC sometimes drops the connection: send input with
  `adb shell input` (`Phone.tap/long_press/drag`). Screenshots, dumps and `set_text` work (with retries).
- Type text with `set_text` on the field (accessibility); don't use `send_keys`, which can switch the
  keyboard (a phone setting).
- Git Bash rewrites `/storage/...` arguments: prefix raw adb calls with `MSYS_NO_PATHCONV=1`.
- Printing UI XML on the Windows console needs `PYTHONIOENCODING=utf-8` (Moon+ uses "√" and such).
- In-reader commands refuse a reader the driver didn't open (it records the reader instance in
  `captures/reader-state.json`). If that happens, the user (or you, if it is your test book) closes it,
  then `open` again.

## 8. Adding a command

1. Write `cmd_<name>(p, book, …)` in `moon_device.py`. Start with `require_reader(p, book)` (or
   `require_test_book`), call `dismiss_popups(p)`, find widgets with `tap_node`/`wait_node`, call
   `p.step("<name>")` after each meaningful step, and raise `DriverError` with a clear message on
   anything unexpected.
2. Register it in `COMMANDS` and, if it takes a book, in `BOOK_COMMANDS` and `test_safety.py` `ARGS`.
   Run `uv run python -m unittest test_safety`.
3. Name it after the Moon+ emulator action it stands for: the backend's `DeviceMoonReader` maps these names one to
   one. Add it to the README table.
