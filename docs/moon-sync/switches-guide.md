# Moon+ sync: switches guide

For the admin who connects Grimmory to Moon+ Reader. The settings are under **Settings → Devices → Moon+ Reader Sync**
and only admins see them. Every switch starts off.

## Before you start: Moon+ must sync by itself

Moon+ has to sync with **Google Drive, automatically**. In Moon+, open the cloud sync settings, choose Google Drive and
make sure *sync manually* is **off**. With it on, Moon+ uploads nothing when you close a book and downloads nothing
when you open one, so Grimmory never sees your progress and Moon+ never sees Grimmory's.

To check: read a few pages in Moon+, close the book, and look at Moon+'s folder in Google Drive. The book's `.po` file
should have been changed just now.

## Before you run this version on your real Grimmory

Moon+ sync isn't in the official Grimmory, only in this fork, and it adds tables to the database. **Back up the database
first**, and restore that backup if you go back to the official version; what was done since, like reading progress and
added books, is lost then. Without the backup, a later official version can leave out a change to the database that has
the same number (V151 to V163) as one of these, without saying so. The same can happen when this fork takes over such an
official version: look at what it says about these numbers before updating.

**If readsync syncs your Moon+ now,** only one of the two may write: see [Retiring readsync](retiring-readsync.md).

## Set up the connection

1. **Make a service account.** In the [Google Cloud console](https://console.cloud.google.com/), choose or create a
   project, turn on the **Google Drive API**, create a **service account** (it needs no roles) and add a **JSON key** to
   it. The downloaded file is a password: keep it out of repositories and chats.
2. **Share Moon+'s folder** in Google Drive with the service account's address, the `client_email` in the key file. As
   **Viewer**, Grimmory can link books and read. As **Editor**, it can also send positions and highlights to Moon+.
3. **Give the server the key file.** Mount it read-only and name its path:

   ```yaml
   services:
     grimmory:
       environment:
         - MOON_SYNC_SERVICE_ACCOUNT_FILE=/run/secrets/moon-sync.json
       volumes:
         - ./moon-sync.json:/run/secrets/moon-sync.json:ro
   ```

   The path can also be entered in the settings, which then wins. Grimmory stores the path, never the key.
4. In the settings, choose the **linked user**, enter the **Drive folder** (its ID or its link) and press **Test
   connection**. It reads the folder and writes nothing. When it works, press **Save connection** and turn on **Enable
   Moon+ sync**.

## Connection

| Setting | Default | What it does | How to check it |
|---|---|---|---|
| Enable Moon+ sync | off | The switch over all others. Off, Grimmory never contacts Google Drive (except for **Test connection**, and to finish a request under way when it is turned off) and nothing is linked, read or written. Turning it on links Moon+'s books. | **Linked books** appears below the settings. |
| Linked user | none | Whose books, progress and highlights are synced. Only books this user can open are linked: a library they aren't assigned to, or a content restriction, keeps a book out. Another user gets links of their own. | A book this user can't open is under *In Moon+ but not linked*, or shows *No access for the linked user* if it was linked before. |
| Drive folder | none | The folder Moon+ syncs to. | **Test connection** shows its name and how many files Moon+ has in it. |
| Service account key file | empty | Path of the key file on the server. Empty uses `MOON_SYNC_SERVICE_ACCOUNT_FILE`. | **Test connection** shows the account's address. |

## Progress

For EPUB, MOBI, AZW3 and PDF; a file ending in `.azw` is an AZW3 here. What sync does with them is under
[How progress is synced](#how-progress-is-synced), and what is different in a PDF under [PDFs](#pdfs).

**MOBI, AZW3 and PDF were added later.** With *Sync progress* on, linked books in these formats are synced from the version on that has
them, by the same rules as any first sync. With their two switches off, that sends nothing, and takes over Moon+'s percentage, or asks when you had read the book on both sides and the two are more than 1% apart. To see
first what it would do, turn on **Dry run** before you update.

| Switch | Default | What it does | How to check it on a phone |
|---|---|---|---|
| Sync progress | off | Moon+'s progress comes to Grimmory when a book is opened in Grimmory's reader, or you come back to one that is open there, when its page is opened or **Sync now** is pressed there, and, with *Exact position in Moon+* on for the book's format, after reading here if it is the newer one. It goes on to KOReader and Hardcover like any other progress. Grimmory's goes back for the formats chosen under *Exact position in Moon+*. **Turning it on syncs every linked book right away**, by [the rules](#the-rules); turn on **Dry run** first to only see in the history what that would do. | Read on the phone, close the book, open its page in Grimmory: the progress follows. |
| Exact position in Grimmory: EPUB, MOBI and AZW3, PDF | off | Grimmory opens the book where Moon+ left off. Off for a format, only the percentage is updated, and the reader opens there, which can be some pages off. Turned on later, the exact place of the last position is added when the book or its page is opened, unless the book was opened in Grimmory's reader, or read on a Kobo or in KOReader, since: then it stays there until you read on in Moon+. | Close a book in the middle of a page you recognize and open it in Grimmory's reader. |
| Exact position in Moon+: EPUB, MOBI and AZW3, PDF | off | Grimmory's position goes to Moon+. Off for a format, **nothing** is sent for it: a percentage alone would leave Moon+'s old position in the file and send the phone back to it. Needs the folder shared as **Editor**. | Read a few pages in Grimmory and go back to the book's page. When its history, opened again after about 2 minutes, says *Sent Grimmory's position to Moon+*, open the book on the phone: Moon+ asks whether to jump, and goes to the first line of the page you were on, or in a PDF to the page. |
| Start books in Moon+ | off | A book that you read here first, and that Moon+ doesn't know yet, gets its position file once you read on in it, and is linked. Moon+ then asks whether to go there when you open the book on the phone. Only for the formats with *Exact position in Moon+* on, and not in a dry run. The file goes by the name that the book's file has here, as a copy on the phone does, and is renamed when Moon+ downloads the book from [Grimmory's catalog](#books-from-grimmorys-catalog-opds). Each book uses up one [spare file](#spare-files) for its position. A [highlight file](#highlight-files-that-grimmory-makes) takes one as well. | Read a few pages here in a book that was never open on the phone. About 2 minutes later its page says *Linked*. Open it on the phone: Moon+ asks whether to jump. |
| Only when Moon+ downloads the book | off | Only does something with *Start books in Moon+* on. For a book that you read on or highlight in here, nothing is made in Moon+'s folder until Moon+ downloads it from [Grimmory's catalog](#books-from-grimmorys-catalog-opds). So no spare file is used for a book that you never open on the phone, but a copy that is on the phone already opens at its own place, see [Books you start here](#books-you-start-here). Books that Moon+ has files of are synced either way. | Read a few pages here in a book that Moon+ doesn't know. About 2 minutes later its page says *Not in Moon+ yet*. Download it in Moon+, wait a few seconds and open it: Moon+ asks whether to jump. |
| Device ID in written positions | Grimmory's own | Which device a position sent to Moon+ says it is from. Grimmory's own is a number that it makes once and keeps. Moon+ ignores a position with its own ID when it opens a book, so *borrowed* only works with Moon+'s own *Sync from cloud*. It is there to compare with readsync, and takes the ID of the book's last position, or else of the newest one in the folder. As long as Moon+ has written none, nothing is sent. | See [check 1](#1-device-id-does-moon-take-a-position-that-carries-its-own), settled on Moon+ 11.0. |

## Highlights

For EPUB, MOBI and AZW3, and with limits for PDF. See [How highlights are synced](#how-highlights-are-synced), [Highlights in PDFs](#highlights-in-pdfs),
[Deleted highlights](#deleted-highlights) and [Highlight files that Grimmory makes](#highlight-files-that-grimmory-makes).

**PDF was added last.** With *Moon+ to Grimmory* on, linked PDFs bring their highlights with their next sync, from the version on that has them. Nothing is sent to Moon+ for a
PDF until you turn on its own switch. To see first what it would do, turn on **Dry run** before you update.

**MOBI and AZW3 were added later.** With *Moon+ to Grimmory* or *Grimmory to Moon+* on, linked books in these formats bring their highlights with their
next sync, from the version on that has them, by the same rules as any first sync. **Sync all** or the background sync does that for all of them. To see first what it would do,
turn on **Dry run** before you update. In a book whose primary file is a MOBI or AZW3, that file's highlights are synced from then on, and no longer those of an EPUB next to it, also
if only the EPUB is on the phone.
With *Create highlight files* on, Grimmory also makes the file for those books of them that have highlights here and none in Moon+'s folder, and uses up a spare file for each. If you have highlights or
bookmarks in such a book on the phone that Moon+ never uploaded, [add a bookmark there first](#highlight-files-that-grimmory-makes), or turn the switch off before you update.

| Switch | Default | What it does | How to check it on a phone |
|---|---|---|---|
| Moon+ to Grimmory | off | Highlights made in Moon+, with their notes and colours, are added to Grimmory, and what you change about them there later on follows. It doesn't need *Sync progress*. **Turning it on syncs every linked book right away**; turn on **Dry run** first to only see in the history what that would do. | Highlight a sentence, close the book, open its page in Grimmory. Its history says *1 new*, and the highlight is there in Grimmory's reader. |
| Grimmory to Moon+ | off | Highlights made in Grimmory, with their notes, are added to Moon+, and what you change about them here later on follows. Moon+ must have made a highlight file for the book, see [below](#to-moon), unless *Create highlight files* is on, and the folder must be shared as **Editor**. It doesn't need *Sync progress*. **Turning it on syncs every linked book right away**; turn on **Dry run** first to only see in the history what that would do. | Take a book with a highlight or bookmark in Moon+, and close it there. Highlight in Grimmory. Two minutes later the book's history says *Highlights sent to Moon+: 1 new*. Open the book on the phone: it is there. |
| PDFs: Grimmory to Moon+ (experimental) | off | New highlights made in PDFs here are added to Moon+, which writes them into the PDF on the phone. Only does something with *Grimmory to Moon+* on. Moon+ must have made a highlight file for the PDF; Grimmory never makes one. What you change or delete here comes to the phone with the next download, see [Highlights in PDFs](#highlights-in-pdfs). **Turning it on syncs every linked book right away**; turn on **Dry run** first to only see in the history what that would do. | Take a PDF with a highlight in Moon+, and close it there. Highlight in Grimmory. Two minutes later the book's history says *Highlights sent to Moon+: 1 new*. Open the PDF on the phone: it is on the page. |
| Delete in Grimmory | off | A highlight deleted in Moon+ is deleted here. Only does something with *Moon+ to Grimmory* on. The book's page lists what was deleted, and [restores it](#recently-deleted-by-sync) within 30 days. **Turning it on also deletes what you deleted in Moon+ before that**, in every linked book right away; turn on **Dry run** first to only see in the history what that would do. | Delete a synced highlight on the phone, close the book, open its page in Grimmory. Its history says *Highlights from Moon+: 1 deleted*. |
| Delete in Moon+ | off | A highlight deleted here is deleted in Moon+, once the phone opens the book. Not for [PDFs](#highlights-in-pdfs), where it goes with the next download. Only does something with *Grimmory to Moon+* on. The same list restores it. **Turning it on also deletes what you deleted here before that**, as far as Moon+ sync was on then, or Grimmory made the book's highlight file and Moon+ hasn't written to it since; turn on **Dry run** first to only see in the history what that would do. | Delete a synced highlight here. Two minutes later the book's history says *Highlights sent to Moon+: 1 deleted*. Open the book on the phone: it is gone. |
| Create highlight files (experimental) | off | Grimmory makes Moon+'s highlight file for a book that has none, but not for a PDF, see [below](#highlight-files-that-grimmory-makes), also for one that Moon+ doesn't know yet. Only does something with *Grimmory to Moon+* on, and not in a dry run. Moon+ only takes the highlights when the phone has the same file as Grimmory. Each book uses up one [spare file](#spare-files), besides the one for its position. **Turning it on makes the file for every linked book whose highlights wait for one**; turn on **Dry run** first to only see in the history what that would do. Off, you make the first highlight on the phone. | Take a book without highlights or bookmarks in Moon+, and highlight in Grimmory. Two minutes later the book's history says *Highlights sent to Moon+: 1 new*. Open the book on the phone: it is there. |

### Before it sends to every book

With **Dry run** off, Grimmory asks before it saves a change that makes it sync every linked book by itself and can write to Moon+. The question says how
many linked books have something to sync then, and nothing is saved until you answer:

- **Dry run first** saves the change and turns on **Dry run** with it. It stays on until you turn it off.
- **Sync for real** saves the change, and syncs.
- **Cancel**, or Escape, leaves everything as it was.

That goes for *Grimmory to Moon+*, for *Sync progress* with *Exact position in Moon+* on for a format, and for *Enable Moon+ sync*, *Background sync*, or
another connection while one of those two is on. It also asks about the other switches under Highlights that sync every book right away when *Grimmory to Moon+* is
on, or progress is sent: each such sync goes both ways, so *Moon+ to Grimmory* can send, too, what was only sent in a dry run before.

Turning on *Exact position in Moon+* for a format waits for the next sync of each book. It asks about that, too, while *Background sync* is on, or all books
are being synced. The same goes for *Start books in Moon+*, and for turning off *Only when Moon+ downloads the book*, as a linked book can lack its position file. For these and for *Background sync* itself, the dry run comes with the next background sync, or when you press **Sync all**.
A dry run doesn't show which position files *Start books in Moon+* would make, nor which files [get the name of a download](#books-you-start-here).

It doesn't ask when nothing is sent to Moon+, when a switch is turned off, or in a dry run. Nor does it ask when you turn **Dry run** off: that starts no sync, and ends one of all books that is still going on, but
the next sync of each book is for real, also that of the background sync if it is on. **Sync all** doesn't ask either. The line next to it says of the last run whether it was a dry run. It only calls it one if
it was that for every book, also when you turned **Dry run** on while it ran.

## Running

| Setting | Default | What it does | How to check it |
|---|---|---|---|
| Dry run | off | Everything is worked out and recorded, but nothing in Grimmory or on Drive changes. Books are still linked. Turned off, the next sync of a book does what the dry run only reported. While it is off, Grimmory [asks](#before-it-sends-to-every-book) before a change here sends to every linked book. | The history has entries marked as dry run, and the progress in Grimmory stays as it was. |
| Background sync | off | Does what **Sync all** does at an interval, not only when a book is opened or closed, see [Sync all and the background sync](#sync-all-and-the-background-sync). | Read a book on the phone and close it, without opening it in Grimmory. After the interval its progress here has followed, and **Linked books** in the settings says when the last run was. |
| Background sync interval | 60 minutes | From 5 minutes to 7 days, from the start of one run to that of the next. | The time of the last run, under **Linked books**. |
| Wait before opening a book | 3 seconds | How long Grimmory's reader waits for Moon+'s position before it opens anyway. A book that you started here, and that the phone hasn't opened yet, can take a little longer than others, as Grimmory looks through the folder for it first. From 0 to 30 seconds. An answer that comes later is still shown. With 0 the book always opens first, and the question comes then. | With the server cut off from the internet, a book opens after this long at the latest. |

## How progress is synced

Opening a book in Grimmory's reader looks at Moon+'s position for it and asks where to go on, and so does coming back to one
that stayed open, see [When the reader opens](#when-the-reader-opens). Opening the book's page looks, too. **Sync now** on that page does as well, and
then sends Grimmory's position to Moon+ if you read on here and *exact position in Moon+* is on. On the book's page the linked
user and admins start this, in the reader only the linked user, and it is always the linked user's progress that is synced. The
page says what was done, and the **Sync history** there and in the settings keeps it for 90 days. With sync turned off, only the
settings show it.

Reading in Grimmory syncs the book by itself, for the formats that are sent to Moon+: about 2 minutes after the last page, or
a few seconds after the reader was closed, if you read for at least half a minute. If Grimmory is restarted in between, or
Google Drive can't be reached then, nothing is sent until you read on or press **Sync now** (which a book that isn't linked yet
doesn't have), or until the next **Sync all** or background sync. Only opening a book in
Grimmory's reader and closing it sends nothing, also when it opens where you were in another file of the book.

What you read on a Kobo or in KOReader isn't sent to Moon+: Grimmory only knows its percentage for certain. After KOReader,
Grimmory's reader can open the book at the start of the chapter, or, when you stopped at a picture, at another picture. Go to
your place there before you press **Sync now**, which sends the page that Grimmory has. In the case of the picture, **Sync all** and the background
sync can send that page as well: go to your place here soon, or answer *Cancel* when Moon+ asks. In a MOBI or AZW3 book the reader opens at KOReader's percentage. Of a PDF read in KOReader, Grimmory takes over
neither the page nor the percentage into its own reader.

### When the reader opens

When the linked user opens a book in Grimmory's reader, it first looks where Moon+ is. If that is more than 1% away from
where the book would open, it asks: *Moon+ is at another place in this book*, with Moon+'s percentage, its chapter, or in a PDF the pages, as far as they are known, and when
it was saved.

- **Jump** takes over Moon+'s position and goes there. If that takes more than 5 seconds, because another sync of the book is
  still going on, the reader goes there already.
- **Stay** keeps Grimmory's, also when Moon+'s is newer, and sends it to Moon+ (with *exact position in Moon+* on). When the
  book's page has taken over Moon+'s meanwhile, that is undone. If Google Drive can't be reached then, a message says that
  the sync failed. The answer is kept, and the next **Sync now** sends it. When you read another e-book file of the book
  last, the reader opens at that one's place, and that is only sent once you read on from there or press **Sync now**. After
  a Kobo or KOReader Grimmory only has a percentage, and nothing is sent before the reader has found the page. A book you
  never read here, or that is at its start, has nothing to send either. In all these cases your place is sent at once if you
  turned a page before the question came, and the question says so. Only the start of the book, or a page that Moon+ has no
  place for, isn't sent even then. Mostly such a page only shows a part of a picture that is larger than the window, in a file that has a text or
  another picture, too. Or it is in a chapter that Moon+ may count in another way, as when the table of contents names a file that is missing.
- **Escape** decides nothing: the book opens where Grimmory is, and the next time that you open it or [come back to it](#a-book-that-stays-open) the reader asks again. Until then a sync
  can decide it by [the rules](#the-rules): opening the book's page takes over Moon+'s position if that is the newer one, and
  reading on here makes Grimmory's the newer one. Not in the first sync of a book: then its page asks as well, also after you read on here. Having opened the book here can be enough for that: when
  something you read here wasn't synced yet, with *exact position in Grimmory* off, or on its first sync if the two places are within 1%. **Sync all** and the background sync don't go by
  opening. The same goes for closing the reader without an answer.

Both are about the position that is shown. When Moon+ has moved on while the question was open, its new place is left as it
is, and asked about the next time, unless a sync has decided it by then, for example because you read on here. If the book's
page has taken over the new place already, **Jump** doesn't leave: the reader asks about the new one. If Grimmory's own
server can't be reached, **Stay** is lost and the reader asks again. The same can happen when it was started again since it
asked and Google Drive can't be reached.

After **Jump** or **Stay** it doesn't ask about that position again, with three exceptions. When the phone uploads it once
more after Grimmory's was sent, for example because you answered *Cancel* there, or goes back to it from another place, it
can be where you want to be. When you jump, go back or read on to about the page you came from and close the book there,
that looks like a reader that was opened too early; **Stay** settles it. And reaching 100% on the last page counts as news, also when the place
is the same.

It doesn't ask when Moon+ has nothing new, or is on the page that opens. For a place less than 1% away the newer side wins
without a question. A position that would be left alone, see below, is asked about however far away it is, and the question
says why.

**A book that isn't linked yet** opens without waiting: mostly Moon+ doesn't have it. Grimmory looks for it meanwhile, and links it when
it is there, see [Which books are linked](#which-books-are-linked). The question then comes when the book is open already.

The reader waits as long as is set under *Wait before opening a book*. If the answer takes longer, the book opens where
Grimmory is, and the question comes then. For a place less than 1% away the newer side wins then, too, and the reader goes
there if it comes within about 10 seconds after the book is open and you haven't turned a page. Otherwise your page doesn't
move, and the page you turned to, or else the next one, is the newer place, also for Moon+. If Google Drive can't be reached,
the book opens without a question, and a message says that the sync failed. When Grimmory's own server is slow to say whether to look at all, the reader waits up to 3
seconds for that, whatever is set.

Until the answer is there, pages you turn aren't saved yet, for about 10 seconds at most: a saved page counts as read just
now. If you close the browser tab in that time, they are lost; closing the book saves them. If Google Drive takes longer than
that, or you close the book before, what you read here can win over Moon+'s position without a question, when the book's page
is syncing at the same time. The page that was only opened is never saved over a position of Moon+'s that was taken over. It
is saved when there is nothing new or Moon+ couldn't be reached, and after **Stay** or **Escape**. In a book of which
Grimmory had no exact place, never read here or read on a Kobo, a page you turn to in that time counts as the one that was
opened: it is sent once you turn another one or press **Sync now**.

In a dry run the question is there too, but the answer is only written down in the history, and the book opens where Grimmory
is. Because nothing is remembered in a dry run, it asks every time.

#### A book that stays open

When you come back to a book that is still open in a browser tab, after the tab was out of view for at least 10 seconds, the reader looks where
Moon+ is as it does when it opens, and by the same rules: for a place more than 1% away from the page that is shown it asks, and it goes to one nearby
without a question, if you haven't turned a page yet and the answer comes within about 10 seconds. Until the answer is there, pages you turn aren't saved, here too for
about 10 seconds at most. **Stay** keeps the page that is shown, also when Grimmory has taken over several places of Moon+'s since. Then, or when you turned a page before the question
came, a day that the book was finished on stays, and the status is that of a book that is being read.

After an undo on the book's page the reader goes back as well, to where Grimmory is by then, also when Google Drive can't be reached.

What is left:

- The reader only looks when the tab comes back into view: another tab was in front, or the window was minimized or completely covered. When it was in view all the time, next to
  another window or on a screen that stayed on while you read on the phone, it doesn't notice, and the next page you turn counts as the newest. Switch to another tab
  for 10 seconds, or close the book and open it again.
- The same goes for an undo after which you are back in less than 10 seconds.
- A page that you turned before a question came is saved once it is there, and counts as the newest: if you leave the question open for some minutes, a sync can decide it for your page.
- When you read on in another of Grimmory's readers meanwhile, as on another computer, the one that stayed open only learns of it once that place was sent to Moon+: then it asks about it, as Moon+'s place, if
  it is more than 1% away. Before that, or when the book's format isn't sent, it stays on its page, and the next one you turn counts as the newest.
- Highlights are only looked for when the book is opened.
- When Moon+ sync was turned on since the book was opened, open it again.

### The rules

- **Only what changed counts.** Grimmory remembers where both sides were when it last compared them. Moon+ writing its
  position again without anyone having read, or a book that was only opened in Grimmory, isn't a change.
- **When both changed, the newer one wins**: the time of Moon+'s file against the time Grimmory saved its progress. That goes
  for going back, too, however far. There is one exception, for a book that you [started here](#books-you-start-here), or that couldn't be started, or whose file was
  renamed for a download: the first time that the phone
  uploads its place, and is more than 1% behind, you are asked, as it can have opened the book before yours was there. With *exact position in Grimmory* off, opening a book here can't be told from reading on
  by a page, so it counts as that when Moon+ went back.
- **The first sync of a book asks** when both sides have a place in it that the other doesn't know, and these are more than 1% apart, whichever is further on or newer. Nothing is taken over or
  sent until you choose, on the book's page or in the reader, or read on here. If you read on in Moon+ instead, you are asked again. Within 1% the newer place counts. Without a question it takes
  Moon+'s place when nobody has read this file here, or it is still at its start, and yours when Moon+ is in the first 1% of the book and yours is the newer one. So when you turn sync on with many books that
  you read on both sides, each of them that is apart asks, and is a [warning](#warnings) until then. Turn on **Dry run** first and look at the history if you aren't sure what it will do.
- **Never back to the start of the book on its own.** When Moon+ is in the first 1% of a book and Grimmory more than 5% further,
  also in another file of the book that was read before that,
  Moon+ may have been reset or installed again, so its position is left alone. If you are reading the book again, it is
  taken over once you are past that first 1%, but not without a question if that was the first sync of the book. In a PDF the first page counts as the start, too, however few pages there are.
- **What was left alone is asked about** when you open the book in the reader, and said on its page, at the top, until it is settled, for 90 days: *Moon+'s position wasn't taken
  over*. **Use Moon+'s position** takes it over after all, **Keep Grimmory's** keeps Grimmory's and sends it to Moon+ (with *exact
  position in Moon+* on): that of the linked file, when the page shows the place of another file of the book, and nothing when
  the linked one wasn't read here. Reading on here settles it, too, and in Moon+ unless it was the first sync of the book: then you are asked again. Until
  then nothing is sent to Moon+ for that book, not by **Sync now** either. The same is shown for an old position that was ignored,
  see below. In a dry run the book's page only says it in the line next to **Sync now**.
- **A sync from Moon+ can be undone**, the last one of each file, for 90 days: **Undo: back to …** on the book's page brings
  Grimmory back to where it was before, also in KOReader and Hardcover, and after you read on here. If another file of the
  book was the one read last then, it is again. A reader that still has the book open goes back, too, when you [come back to it](#a-book-that-stays-open) after
  10 seconds or more. The book's status and
  the day it was finished go back too, unless you set the status by hand since or read another file of the book; for syncs from
  before this was built, only the percentage goes back, not the status or the day. Only the last sync: once Grimmory took over the next position, there
  is no going back to before the one before, but the history says where that was. Opening the book's page is a sync, too, so
  don't read on on the phone before you undo. The button is only there while progress sync is on: undo first, then turn it off. A place from a Kobo or KOReader comes back
  by its percentage. With *exact position in Moon+* on, Moon+ gets the old place at once,
  or with the next **Sync now** when Google Drive can't be reached. The phone asks about it when it opens the book: reading on there
  from its own place counts as the newer reading and is taken over again. A file that wasn't read here before
  is unread again, and nothing is sent.
- **Old positions are ignored.** Moon+ sometimes uploads a position it was at earlier. One that was synced or decided on
  before and isn't the last one is taken for that, and so is one at most a few lines from a place that Grimmory sent earlier.
  If you did go to such a place on the phone, back or by reading on, press **Use Moon+'s position** on the book's page, or turn a page on the phone. The end of the book is never old when Grimmory is within 5% of it.
- **Each file has its own progress.** When a book has several, the one that was read last decides whether the book is read,
  and only that one goes on to KOReader and Hardcover. EPUB, MOBI and AZW3 files of one book share the place where
  Grimmory's reader opens them: that of the one read last. KOReader only gets a place from
  Grimmory when that is the book's primary file and an EPUB. After another of these it gets none, also not the one it had uploaded
  itself before. It is different with a PDF, comic or audiobook: when one was read last, KOReader gets the EPUB's old place, with the
  other file's percentage. A Kobo that syncs with Grimmory can be sent to another chapter when another e-book file of the book was read last. And when an EPUB was read on the Kobo and then in KOReader,
  the Kobo can open the right chapter, but at the spot where it was before. All of that is so without Moon+ sync, too.
- **The percentage is Grimmory's**, for the place where Moon+ is, so it can differ from the one the phone shows: mostly a little, in some books by 20 points and more ([section 8](#8-random-places-in-many-books)).
  Only the end is Moon+'s: at 100% there, the book is read here, unless another file of it was read since. The day it was
  finished is that of Moon+'s file, not the day Grimmory looked.
- **Resetting the progress** in Grimmory doesn't bring back a position that was synced before, but the reader can ask about it.
  One in Moon+ that wasn't synced yet still comes.
- **A status you set by hand stays** until you read on in Moon+. A book marked as read here that Moon+ left at 98% is still
  read after its first sync; reading in it again on the phone makes it *Reading*, as in Grimmory's reader. At the first sync,
  opening and closing it on the phone after you set the status counts as reading.
- When the exact place can't be found in Grimmory's file, Moon+'s percentage is used. With *exact position in Grimmory*
  on, the history says so, and also when the place can be off: past the end of a chapter's text, as in another edition of
  the book, the end of that text is taken.
- **In a few MOBI and AZW3 books no exact place is known**, in some parts or anywhere: protected ones, dictionaries, comics and
  others with fixed pages, and damaged ones ([mobi-decoding.md](mobi-decoding.md), "Known gaps"). Only the percentage comes from
  Moon+ then, and nothing is sent to it. With *exact position in Moon+* on, the book keeps a [warning](#warnings) that your place
  wasn't sent once you read on in it here.
- **Some EPUBs have no exact places either**: those in which Moon+ takes the chapters from the newer kind of table of contents (the *nav* document of an EPUB 3), because it is the only one,
  or differs from the older one (*NCX*) and has at least as many entries; and those with a table of contents that Grimmory can't find, or reads in another way than Moon+ ([section 8](#8-random-places-in-many-books)). Only the percentage comes from Moon+, nothing is sent, and their
  highlights are left out both ways. With *exact position in Moon+* on, the same [warning](#warnings) stays once you read on here.
- **Moon+'s web view mode**: only going to another chapter counts, as Moon+ gives the start of the
  chapter as its place. A place sent from here opens at the top of its chapter.
- **With Moon+'s page numbers for the whole book on** (not the printed ones, *EPUB page numbers*), it gives whole percentages, and says 100% a little before the end. The book can count as read here then.
- **While Grimmory can't read the book's file**, as when its drive is missing, only the percentages are compared. What was decided that way stands until you read on, here or on the phone, or choose on the book's page. If Moon+'s place was taken over, its exact place is added once the file can be read.
- **After 90 days**, when the history has forgotten a place, it is news again if the phone uploads it once more, and can win as the newer one. *Undo* brings you back. A question on the book's page that nobody
  answered is gone by then.

What goes to Moon+:

- **The first line of the page** in Grimmory's reader, as Moon+ gives its own place, or the page of a PDF. Moon+ asks when you open the book, and
  only when that line is more than a line or two away from its own place. Answering *Cancel* keeps the
  phone where it is; once you read on there, that counts as reading in Moon+. For the very start of a book it never asks, unless the book starts with a picture in a line of its own, as most covers are.
- **Only when you read on here.** Moon+'s position is looked at first, and it is left alone if it is the newer one. If it
  changes while Grimmory is sending, it is looked at again. A position that was left alone isn't
  written over either, until you choose **Keep Grimmory's** or read on in Grimmory.
- **Never a percentage alone.** When the place isn't found in Moon+'s text, nothing is sent and the history says so. That
  can also be a picture larger than the window when you scroll instead of turning pages: go on to some text, and a page
  further.
  One that can be a few words off is sent, and the history says that too.
- **The percentage is Grimmory's here too**, for the first line of the page and cut to one decimal, as Moon+ does. On the
  last page it is 100%.
- **What was sent isn't news.** Moon+ writes the start of the line it jumped to as its own place, which can be a line back. That doesn't come
  back to Grimmory; reading on by a page does.
- **After Cancel**, Moon+ can write its old place over the one that was sent. Going back to that old place on the phone by hand
  looks the same, so Grimmory keeps its own and asks on the book's page. It sends its place again when you choose **Keep
  Grimmory's** or read on here.
- **A book that Moon+ never wrote a position for** gets one if it has highlights in Moon+, which show that the phone has it (not those that Grimmory put there itself), or
  with *Start books in Moon+* on, see [Books you start here](#books-you-start-here). Either way it takes a
  [spare file](#spare-files); without one, the history says so. Otherwise nothing is sent until you opened and closed the book
  on the phone.

If Moon+'s folder has the same file name with another number too, a copy or another volume, the history of the linked book
mentions that it isn't synced.

### PDFs

- **It is the page that is synced**, not the place on it: Moon+ doesn't say in its file how far down the page you are. Its text reflow
  mode gives the page, too.
- **The reader asks by the same 1%** as in any book: in a PDF of 338 pages, from 4 pages on. The phone asks about any other page, but
  never about the first one.
- **Going back to a page that was synced before** looks like an [old position](#the-rules), as a page is all there is to tell places by. The
  reader and the book's page ask about it then. Turning one more page on the phone settles it, unless that one was synced before, too.
- **With several pages in the window**, the page that the book was opened at, or that you went to by its number or the slider, counts
  until you scroll or turn pages. From then on it is the one that the reader takes for the current page, and whose number it shows at the
  bottom. Of two side by side that can be either.
- **With *exact position in Grimmory* off** the reader opens the page that the percentage comes to. Up to about 1,000 pages that is the
  same page; in a longer PDF it can be a few pages off.
- **After readsync** the first sync corrects the page: readsync gave Grimmory Moon+'s number, which counts from 0, so its PDFs opened
  one page too early. It can't always tell in a PDF of more than about 650 pages, nor once you opened the PDF in Grimmory's reader after
  readsync's last sync. The phone can then offer to go back one page.
- **A PDF that Grimmory can't open** only gets Moon+'s percentage, and the history says so. The page is added once the file can be opened.
- **A PDF with fewer pages than the phone's** also only gets the percentage once Moon+ is past its last page. Until Moon+ is on a page that
  it has, nothing is sent back: the same page has another text there.
- **In a PDF whose pages are cropped differently** (left and right pages, for a book with margins cut off), Moon+ can open the page after the
  one that Grimmory sent, with a strip of the right one at the edge of the screen. Moon+'s own jump does that, as it keeps the place across
  the page that it was at, and it counts from there on: Grimmory then gets that next page. Turn back a page after *OK*. See
  [7c](#7-pdfs).
- **Highlights in PDFs** have [rules of their own](#highlights-in-pdfs).

### Books you start here

With *Start books in Moon+* on, a book that Moon+ has nothing of gets its position file about 2 minutes after you read on in it
here, or a few seconds after you close the reader, if you read for at least half a minute. From then on it is linked and syncs both ways like any other.

- **Only books you read.** Opening one isn't reading. A book you read here before the switch was on gets its file once you read
  on in it, never the whole library at once.
- **It goes by the name of the file.** Grimmory can't see the phone, and Moon+ only looks for the position under the name of its own copy. A copy that is on the phone
  already mostly has the name that the file has here, so the book is started under that: `Dune (1965).epub.po`. Moon+ asks when you open that copy, also if you had read it before.
  If you go on reading there without having been asked, as when the phone was offline or the book was open already, and get further than here, its place is taken over: Grimmory can't tell that
  from having been asked. The book's page has *Undo* then.
- **When Moon+ downloads the book from [Grimmory's catalog](#books-from-grimmorys-catalog-opds)**, it calls it by its title and authors: `Dune - Frank Herbert.epub`. The files in Moon+'s folder get that
  name right after the download, whoever wrote them, so that Moon+ asks when you first open it. That takes no other spare file, and nothing is left over. Before that the book is synced, so that what you read last
  in an older copy isn't lost. If the page here still asks which of two places to keep, answer that before you download the book: opening the download at its start replaces Moon+'s place. If you had downloaded it before you read here, it is started under that name.
- **From then on the download counts**, and no longer an older copy on the phone. When you read on in that one, Moon+ makes a new file for it, which **Linked books** has under *In Moon+ but not linked*.
- **A download that you never open only counts for a day.** You can have cancelled it, or not kept it. After that the book goes to the older copy as soon as you have read on in that one, and back to the
  download once you open it. Until then **Linked books** has the download under *In Moon+ but not linked*: only delete its files if you didn't keep it. If you had opened the download, and want to go on with the older copy, wait until a day after the download. Then delete the download's `.po` and `.an` in Google Drive, read on in the older copy, and press **Sync all**. Any earlier, the older copy's file gets the name of the download again.
- **Don't open the older copy within 10 minutes of the download.** Moon+ still knows its file then and writes that copy's place into it, as its own, so it doesn't ask when you open the
  download. If that then takes your place here to its start, the book's page has *Undo*. The download also counts as opened then, so going back to the older copy takes deleting its files, as above.
- If you open the download within a few seconds, Moon+ can be
  faster, and opens it at the start without asking. Your place here isn't lost. Close the book on the phone, press **Sync now** on its page here, and open it on the
  phone again: then it asks. If you read on there and are still more than 1% behind, the page here asks which place to keep.
- If the files can't be renamed right after the download, as when Google Drive can't be reached, the next sync of the book does it, but not opening the reader. The history says so then. A folder that is shared as
  **Viewer** stays as it is: the book goes on with the older copy until Moon+ has uploaded something for the download. So does a book without any file that may be renamed, as one
  without a highlight file whose format has *Exact position in Moon+* off.
- **When Grimmory doesn't know of the download**, as from before it wrote them down, the link goes to Moon+'s own file as soon as you have opened and closed the
  book on the phone, and open it or its page here, or all books are synced. Your place here isn't lost: as long as Moon+ is in the first 1% of the book, yours
  is kept and goes to the phone with the next sync that sends. If you read on there meanwhile, you are asked which place to
  keep. What Grimmory made is left over, the position file and the highlight file if there is one, and their spare files are used up. **Linked books** says so, and you can delete them in Google Drive.
- **Any other name is never found.** Then both the link and the spare file are wasted. A number at the end of the name that the file has here is
  [ignored](#which-books-are-linked), but not when the book was started under that same name: when the phone's is `Dune_230.epub` and Grimmory made
  `Dune.epub.po` or `Dune.epub.an`, that is another volume. To link the phone's after all, delete both in Google Drive, or the one that is there, and press **Sync all**.
- **A download with a long title and authors can't get the place**: Moon+ cuts a name of more than 100 characters and adds a random number, which Grimmory can't
  know. The files keep their name, and the download is linked once you opened and closed it on the phone. A book that you had downloaded like that before you read here isn't started.
- **Nothing is made when the name isn't clear:** when another book's file has exactly that name. A download whose name another book's file has here keeps the older name, too.
- **With *Only when Moon+ downloads the book* on**, nothing is made before the download, and the page says *Not in Moon+ yet*. The download then makes the position file, with your place of that
  time, if you had read on or highlighted in the book here, not if you only opened it. A copy that is on the phone already opens at its own place. It is linked once you closed it there and open the book or its page here, and if the two places are more
  than 1% apart, you are asked. Not while Moon+ is in the first 1% of the book: then yours is kept and sent. An AZW3, which can't be downloaded from the catalog, and a download with a name of more than 100 characters never get a file this way.
- If you opened the book on the phone in the meantime, Grimmory finds Moon+'s own file and links that. Which place counts then
  goes by [the rules](#the-rules), as in any first sync.
- If Google Drive can't be reached before the book is linked, a message says so, and it stays *Not linked*, without a word in the
  history. After a restart in between only the *Not linked* is left. There is no **Sync now** for it yet, and **Sync all** doesn't
  start books: it is tried again when you read on.
- If something goes wrong after it was linked, such as no spare file being left, the history says so, the page says
  *Moon+ file missing*, and it is tried again when you read on, press **Sync now** or download it with Moon+.
- **Its highlights** go along only with *Create highlight files* on, see [below](#highlight-files-that-grimmory-makes).
- **To undo it**, delete the book's `.po` in Google Drive, and its `.an` if Grimmory made one. If the phone had the book open in the last 10 minutes, wait that long
  before you open it there again: until then Moon+ goes on writing into the deleted files, in Drive's trash. Grimmory doesn't make the `.po` again, unless the phone uploaded highlights
  of the book, its progress was never synced before you deleted the file, or its file in Grimmory was replaced since.

## Spare files

Moon+ only sees files in Google Drive that it made itself. One that Grimmory adds stays invisible to it, whoever's login makes
it: Moon+ then doesn't ask, and makes a second file of the same name (tried on 2026-12-26). But a file that Moon+ made stays
visible to it when Grimmory renames, moves and rewrites it (the same day, on Moon+ 11.0). So Moon+ uploads a stock of files that mean nothing yet, and Grimmory turns
one into the position file of each book you start here, and with *Create highlight files* on, one into the highlight file of each book that has none, except PDFs.

**How many are left** is said under **Linked books** in the settings, while *Start books in Moon+* or *Create highlight files* is on. The history of a book
says *There is no spare file left* when it needed one and there was none.

### Upload spare files

For the first time, and again whenever they run low. New ones just add to those that are left.

1. **Make the files** on a computer. With this repository: `just device make-spares <full path of a folder>` makes 1000 of them, in a folder
   named `Grimmory spares`; a number after it makes another amount. Without it, in PowerShell:

   ```powershell
   $batch = Get-Date -Format yyyyMMddHHmm
   1..1000 | ForEach-Object {
     $part = "Grimmory spares/$batch-{0:00}" -f [math]::Ceiling($_ / 100)
     New-Item -ItemType Directory -Force $part | Out-Null
     Set-Content -NoNewline "$part/grimmory-spare-$batch-$('{0:0000}' -f $_).po" 'spare'
   }
   ```

   The names matter: the folder is called `Grimmory spares`, and each file starts with `grimmory-spare-`. They can be in folders
   directly within it, but no deeper. Use new names each time, as Moon+ skips a name that it uploaded a few minutes ago.
2. **Copy the folder** `Grimmory spares` to the phone, into the internal storage.
3. **Let Moon+ show Google Drive:** in Moon+, open **My Files**, tap **Local Files** at the top, then **+ (Options)**, tick
   **[Gdrive]** and press **OK**. You can untick it afterwards.
4. **Upload it with Moon+**, not with the Google Drive app or a browser: go to the folder in **My Files**, press it long,
   and tap **Copy**. Tap **Local Files** and choose the Google Drive icon, go to **Apps**, then **Books**, and tap **Paste**. Moon+ uploads
   about one file every two seconds, so 1000 take about half an hour. Keep the screen on and Moon+ in front.

   If it breaks off (*connection abort*), copy and paste the same folder again: Moon+ skips what is there already. It checks each
   of those, too, so it goes faster when you first delete from the phone the numbered folders that are complete.
5. **Move the folder into Moon+'s sync folder** on [drive.google.com](https://drive.google.com): right-click `Grimmory spares`
   in **Apps > Books**, choose **Organize > Move**, and pick the folder you entered as *Drive folder* (usually **Apps > Books >
   .Moon+ > Cache**). Moon+'s own list doesn't show that folder, which is why it takes this step. If one of that name is there from
   last time, leave it: Grimmory uses both.
6. **Check:** open the Moon+ settings in Grimmory again. With *Start books in Moon+* or *Create highlight files* on, **Linked books** says how many spare files are left. Google takes a
   minute or two after the move until Grimmory sees them all.
7. Delete the folder from the phone.

Don't upload them right into Moon+'s sync folder, without a folder of their own: Moon+ reads the list of that whole folder again and again, and Grimmory only looks in `Grimmory spares`.

## How highlights are synced

Highlights are synced with their text, note, color and style (highlight, underline, strikethrough or squiggly). *Moon+ to Grimmory*
brings those that you make in Moon+ here, *Grimmory to Moon+* sends those that you make here there. Only the linked user's are synced. What you
write with **Add Note** on a selected passage in Grimmory's e-book reader is kept apart from highlights, and stays here.

Every sync of a book's highlights does both, as far as the switches are on: first it takes over what is new in Moon+, then it sends what is
new here. That happens

- when a book is opened in Grimmory's reader, or its page is opened. The reader doesn't wait for it: Moon+'s highlights show up a moment
  after the book is open.
- with *Grimmory to Moon+* on, about 2 minutes after you last made, changed or deleted a highlight here, or a few seconds after you closed the reader, if you read for at least half a minute.
- by **Sync now**, **Sync all** and the background sync.
- with [*Create highlight files*](#highlight-files-that-grimmory-makes) on, also right after Moon+ downloaded the book from Grimmory's catalog, and when reading on here starts it in Moon+.

### Both ways

- **Changes follow**: another color, style or note on one side changes the same highlight on the other. The note is one thing, and color and
  style are another: a new color on the phone leaves the note you wrote here alone. When both sides changed the same one since the last sync, the
  newer change wins, by the phone's clock and Grimmory's. There is only one time for the whole highlight on each side, and in Grimmory
  a sync that changes it counts, too. In rare cases an older note wins then. With *Grimmory to Moon+* on, it replaces the other one on the
  phone, too.
- **What is on both sides already isn't added again**, whether you made it by hand or readsync brought it: one at the same place with the
  same text is taken for the same highlight. The newer one's color, style and note count then, but a note is never lost to a highlight without
  one. When several could be meant, none is touched and the history says so.
- **What is left out** is in the history, with the start of its text and the reason. Up to 20 are listed. They are tried again the next
  time that Moon+'s file changes, and those from here also when a highlight here does.
- **Deleting** has two switches of its own, see [Deleted highlights](#deleted-highlights).
- **One file per book.** Grimmory has highlights by book, not by file. When a book has several files, those of its primary file are
  synced. When that is a PDF or another format without them, those of its first EPUB are, or without one, of its first MOBI or AZW3. Grimmory has those of PDFs apart, so the book's
  PDF is synced as well: the primary file, or else the first PDF. When you move the file to another book, its
  highlights come there, too, if it is the one that is synced there, and those in the old book stay.
- **In another file of the same book, highlights look wrong.** The reader shows all of a book's highlights in whichever of its files you open. But a place in the EPUB
  is mostly another one in the MOBI or AZW3, and the other way round: a highlight then covers other words, or only is in the list. That is so without Moon+, too. In the file
  that you made it in, it is right. One that you made in another file than the one that is synced is only sent to Moon+ if its words are
  at that place there, or once in the part of the synced file with the same number. For a single word, that can be another passage.

### From Moon+

- **Moon+ uploads them when you close the book**, and only after you changed something about them. Highlights from before it
  synced with Google Drive aren't there: a book that has none here may just never have uploaded them. Add a bookmark in it on the phone and close it.
  That uploads all of its highlights, and you can delete the bookmark afterwards. To see which books have some, look for files ending in `.an` in
  Moon+'s folder in Google Drive.
- **Only where the text is the same.** A highlight goes to the place in Grimmory's file that has its text. If another text is
  there, as in another edition or with highlights from an old version of Moon+, it is looked for in that part of the chapter, and taken if it is there once. Otherwise it is left out,
  as is one that goes over two files of the book, or over a page break in a MOBI, or that has a text or note of more than 5,000 characters.
- **Not in every MOBI or AZW3.** Some have no exact places here, all of them or a part: protected ones, dictionaries, those with a fixed layout, such as comics, and a few that are damaged or
  made in an odd way ([the list](mobi-decoding.md#known-gaps)). Their highlights are left out both ways, and the history says so. The same goes for [some EPUBs](#the-rules).
  Only when Moon+ has no highlight file for the book, and *Create highlight files* is off, yours are said to wait for one first, although they won't be sent then either.
- **Bookmarks stay in Moon+**, and opacity does, too, as Grimmory's highlights have none.

### To Moon+

- **The phone gets them when you open the book there**, or come back to it from another app. Until then they are only in Moon+'s file in
  Google Drive.
- **Moon+ must have a highlight file for the book.** Grimmory adds to it, and only makes one, except for a PDF, with [*Create highlight files*](#highlight-files-that-grimmory-makes)
  on. Without one, your highlights wait, and a [warning](#warnings) says so. Make one highlight or bookmark in the book on the phone and close it. The next sync of the book sends all that
  wait. Without that switch, the same goes once you have deleted every highlight and bookmark of the book on the phone, as Moon+'s file is of no use then. When you
  delete the last one here instead, Grimmory can go on using the file.
- **Two can't start at the same character.** Moon+ would lose one of them without a word. So a highlight that starts where Moon+ has a
  bookmark or another highlight isn't sent. A warning says so, and the history says which. A bookmark is at the first character
  of its page, so that mostly happens at the start of a chapter. Delete one of the two; on the phone, close the book afterwards.
  Grimmory only knows of those that Moon+ has uploaded: see [Highlight files that Grimmory makes](#highlight-files-that-grimmory-makes).
- **Not everything has a place in Moon+.** It cuts long chapters into parts, and can't highlight over two of them. Text that it doesn't show, or shows
  differently, isn't sent either, unless it is text in the middle of the highlight that Moon+ hides, as the stars that some books have for a picture
  between two scenes: Grimmory's reader hides those, too. What only Moon+ shows there, as the line between two scenes (`<hr>`) or the page number of the
  printed book, doesn't keep it back either. The history says so, and mostly also when a highlight was sent whose place in Moon+ isn't certain. While the book has no highlight
  that was made on the phone in the last 365 days, Grimmory only assumes how Moon+ counts characters there, and doesn't say so: see [which settings matter](#a-book-opens-at-the-wrong-place).
- **The rest of Moon+'s file stays as it is**: bookmarks, and highlights that aren't here. Only what is left of a deleted highlight goes when it is in the way, or when
  Moon+ couldn't read on after it, or would take it for a note. And the size of the book in it is brought up to date.
- **Nothing is written over a change from the phone.** When Moon+ uploads its file while Grimmory works on it, Grimmory starts anew with
  that one. And when the book was open on the phone while a highlight was sent, the phone's next upload doesn't have it. Grimmory notices, and
  sends it again.
- **With only *Grimmory to Moon+* on**, what you change in Moon+ stays there. It isn't replaced by what is here, unless you change that, too, later.
  The history says which of the two happened when both changed.
- **A note that you delete on the phone can come back once**, if you delete it before Moon+ has uploaded the highlight with it, and the highlight
  was new, too, or you also changed its color. Grimmory can't tell that from a phone that hasn't got the note yet, and rather keeps it.
- **Moon+ makes one of two highlights** that have the same text and color and start within a few words (10 to 50 characters) of each other, as when you
  highlight the same word twice in a sentence. Grimmory's then comes back to Moon+'s file after each upload, and the history says *1 new* each time.
  Give one of them another color. When it was Moon+ that had the first of the two, that one is dropped there, and stays in Grimmory. Of three or more in a row, one can be taken for deleted: [restore it](#recently-deleted-by-sync).
- The phone shows a new highlight in the color that it has here, as see-through as Moon+'s own usually are.

### Highlights in PDFs

Moon+ keeps a PDF's highlights in two places: in the PDF file on the phone, which is what the page shows, and in its own list, which goes to the highlight file. Of a highlight file from elsewhere it only
takes what is new. It ignores changes and deletions in there. So the two directions aren't alike:

| | Moon+ to Grimmory | Grimmory to Moon+ |
|---|---|---|
| New highlights, with note, color and style (highlight, underline, strikethrough, squiggly) | yes | yes, with *PDFs: Grimmory to Moon+* on |
| Changed notes | yes | with the next download |
| Changed color or style | no: Moon+ doesn't write that down, only the PDF on the phone has it, until the next download gives it the color from here | with the next download |
| Deleted highlights | yes, with *Delete in Grimmory* on, by [nearly the same rules](#deleted-highlights) and with the same list to restore them | with the next download, whether *Delete in Moon+* is on or not |
| Drawings, text boxes and the like | no | no. Those made in Grimmory stay there; those made on the phone are [lost with the next download](#highlights-in-pdfs) |

**The next download.** When the phone has a highlight in an older version, or one that was deleted here, the book's page says *Download this PDF again in Moon+*. To do that:

1. If you drew or wrote on the PDF on the phone, or recolored highlights there, and need that, copy the file to another folder first: see below.
2. Close the PDF on the phone, so that Moon+ uploads what you highlighted there last. Leave it with the home button once before: what was highlighted right before closing can be missing otherwise.
3. In Moon+, open [Grimmory's catalog](#books-from-grimmorys-catalog-opds), and download the PDF again. Moon+ writes over the file that it downloaded before. *Download* is greyed out right after a download: go back to the
   list and open the book there again.

Grimmory looks for new highlights on the phone first, and then gives Moon+ of the linked user a copy of the PDF with the highlights in it, as they are here. The PDF in the library isn't changed, and other
apps get it as it is. The message on the book's page is gone once the phone has all of it. Moon+'s own list of highlights, under its bookmarks, can go on showing the old ones. The page shows the new ones.

- **A PDF that you copied to the phone** yourself has another name than the download, so the phone then has both. The book is linked to the [download](#books-from-grimmorys-catalog-opds) from then on; read on
  in that one. To keep one file, replace the PDF on the phone by the downloaded one, under the old name.
- **Only the Book Viewer counts.** What you highlight in the *Doc Viewer*, the other way that Grimmory's reader shows a PDF, goes into the PDF file in the library itself. It isn't synced, and only gets to the phone when the PDF is downloaded.
  Highlights from Moon+ show in the Book Viewer.
- **Without *Delete in Grimmory***, a highlight that you deleted on the phone is still here, so the next download brings it back.
- **A highlight that you delete on the phone and make again on the same words** in another color, before Grimmory has looked, keeps its color here: Moon+'s file says no more than that it was changed. Rarely it is deleted here instead: [restore it](#recently-deleted-by-sync).
- **Leave a PDF with the home button once before you close it**, if you changed highlights. When it is closed with the back button, Moon+ can forget to upload the change, and then sends it only with the next one. After a deletion it can even send
  that deletion alone, as if there were no other highlights. Grimmory then deletes only the one that Moon+ names, and keeps the others. So one that you deleted before that, when Grimmory hadn't looked in between, stays here, and can come back
  to Moon+'s list: delete it here, and again if it comes back.
- **Drawings, text and shapes that you added on the phone are lost with the next download**, and so are new colors for highlights that were there already, as Moon+ writes over the file that has them. It doesn't say anything of them in its highlight file, so Grimmory can't
  put them into the new copy, nor warn of them. If you have some, copy the PDF on the phone to another folder first.
- **Don't download a PDF again during a dry run.** Nothing is changed on the phone then, so Moon+ gets the PDF as it is in the library, without highlights. The book's page doesn't advise it then. If you did, download it once more
  after the dry run. The same happens if Grimmory can't write the highlights into a PDF; its log says so.
- **Turn on *Moon+ to Grimmory* as well.** Without it, Grimmory doesn't know what you highlighted on the phone, so a download lacks that. The book's page doesn't advise one then.
- **Highlights from the phone that the history says were left out** are missing in a download, too. One that reached Grimmory only after the download is missing in it as well, and the book's page advises another.
- **A PDF that already has highlights in it**, like one that you copied from the phone into the library, keeps them: Grimmory only adds to what is in the file. Use the PDF without them in the library.
- **Without *PDFs: Grimmory to Moon+*** a download only has the highlights that Moon+ had before, as they are here now. Highlights made here aren't added.
- **Look at the first highlights that you send.** Moon+ counts the characters of a page in its own way, and marks by these numbers alone. How it counts was only checked on a phone with two PDFs, and never with pages that the PDF itself turns, often those in landscape between upright ones. In another PDF a highlight can be on other
  words on the phone. Another download should put that right, as the PDF itself has them where they belong, but maybe not on such turned pages.
- **Some can't be sent.** Where Grimmory isn't certain how Moon+ counts the characters, as with odd gaps between words, it doesn't send the
  highlight, so that it doesn't mark something else. Nor does it send one around a highlight that Moon+ has, or one of the same text as another on that page, as Moon+ wouldn't draw it. All of them come with the next download, and the book's page says so.
- **What is only in the PDF** on the phone, as those are, isn't in Moon+'s list. When you delete or change such a highlight on the phone, Grimmory doesn't get to know, and the book's page can advise a download that isn't needed.
- **Highlights from Grimmory's former PDF reader** (made before April 2026, in a PDF where you changed none since) aren't synced until you make, change or delete one in that book here. Until then the history
  says that Moon+'s were left out. When you do, the reader saves all of them anew, as it shows them.
  **There is no way back.** The reader only takes over highlights, drawings and text, and these only roughly. A highlight over several lines becomes one box around all of them, and can be at another height. So look at them in the reader first. If they are wrong there, change nothing
  in that book, or back up the database before.
- **A highlight that you changed here and deleted on the phone** before the next download stays here, whichever was later. With *PDFs: Grimmory to Moon+* on, it goes back to the phone.
- **If you undo a deletion in Grimmory's PDF reader** some minutes later, the next sync can delete the highlight again with *Delete in Grimmory* on, as if you had deleted it on the phone: [restore it](#recently-deleted-by-sync). An undo right after a sync can take back what just came from Moon+.
- **A highlight that you deleted on the phone is still here?** Moon+ can take it off the page and keep it in its own list, and then says nothing of the deletion. Look in Moon+'s bookmarks and highlights of the book, delete it there,
  too, and leave the PDF with the home button.
- **Another edition on the phone**, with more or fewer pages, sends nothing and gets nothing. Its highlights are left out, and the history says so.
- **Grimmory makes no highlight file for a PDF.** Make one highlight or bookmark in it on the phone first.

### Highlight files that Grimmory makes

**Experimental.** With *Create highlight files* on, the first highlight that can be sent makes Moon+'s highlight file, and you needn't highlight on the phone first.

- **The phone needs the same file as Grimmory.** Moon+ compares the size of its copy of the book with the one in the highlight file, and when they are more than
  100,000 bytes apart it ignores the highlights without a word. Grimmory can't see that: its history says that they were sent. With a book from
  [Grimmory's catalog](#books-from-grimmorys-catalog-opds) that fits by itself: Grimmory remembers how large the file was when Moon+ downloaded it, also when it writes another cover into it later. Moon+ also says the size with highlights of its own.
  It can only go wrong with a book that you copied to the phone, as you have to with an AZW3, or downloaded with an older version of Grimmory, and that was changed here since. Then download it
  from the catalog again, or copy the AZW3 again. Or make a highlight or bookmark in the book on the phone and close it: Moon+ uploads its own highlight file then, and with the next sync yours
  go into that one.
- **If a book has highlights or bookmarks on the phone that Moon+ never uploaded**, as those from before it synced with Google Drive, add a bookmark there first and
  close the book: Moon+ then uploads its own file with all of them. Grimmory can't see them otherwise, and one of yours that starts at the same character as one of
  them replaces it on the phone, note included, without a word. So do that before you turn the switch on, as it makes the files of all books whose highlights wait.
- **A book that Moon+ doesn't know yet** is started and linked about 2 minutes after you made or changed a highlight in it, under the same name and by the same rules
  as when you [read on in it](#books-you-start-here), but without a position. That takes *Start books in Moon+* as well, and reading on, or whatever else syncs the
  book's progress after that, such as **Sync now**, **Sync all** or downloading it. When reading on starts a book, the
  highlights that it has already go along. Opening a book never starts it, nor does deleting a highlight, or **Sync all**. If Google Drive can't be reached before
  the book is linked, it is tried again when you make or change another highlight, and with *Start books in Moon+* also when you read on.
- **When Moon+ downloads the book from the catalog**, its highlight file gets the name of the download together with the position file, see [Books you start here](#books-you-start-here), also one that Moon+
  made for an older copy. The bookmarks in it go along. Highlights that the new copy hasn't shown Grimmory yet don't count as deleted when they are missing there. If that can't be done right after the download, the next sync of the
  book does it, and no file is made under the old name until then. With *Grimmory to Moon+* off, Moon+'s highlight file keeps its name.
  When another book's file has exactly the name of the download, the highlights go on waiting: rename that file, or give this book another title, and
  download it again. If the title and authors come to more than 100 characters, Grimmory can't know the new name, and the highlights still go to the first one, until you highlight something in the
  book on the phone or read on there.
- **With *Only when Moon+ downloads the book* on**, highlights in a book that Moon+ doesn't know wait for the download, without a warning. Only with *Start books in Moon+* on.
- **A file with only deleted highlights**, which is what Moon+ leaves when you delete the last one on the phone, is made usable again. That takes no spare file.
- **A highlight file that was deleted in Google Drive isn't made again**, as the phone can have highlights that a new one wouldn't have. Nor is one made when the
  book's position file was deleted there after it was synced. Both only as long as the book isn't linked anew: under another name, or because its file in Grimmory was
  replaced. New highlights wait until you highlight something in the book on the phone, or, if it was only the position file, until Moon+ uploads that again. So deleting it is also how to undo it, before the phone has opened the book.
- **Without a spare file** the history says so, and it is tried again with the next sync of the book.

### Deleted highlights

Each way has its switch: *Delete in Grimmory* for what you delete in Moon+, *Delete in Moon+* for what you delete here. Nothing asks first; what sync
deleted can be [restored](#recently-deleted-by-sync) for 30 days.

- **Without its switch**, a deleted highlight stays on the other side, and doesn't come back on the side where you deleted it, unless the book is linked anew. Even then it doesn't come
  back if Grimmory made the highlight file and Moon+ hasn't written to it since. One that you
  deleted here also comes back when you change it on the phone later, and one that you deleted in Moon+ if Grimmory never saw a file of Moon+'s with it.
- **While *Enable Moon+ sync* is off**, Grimmory doesn't write down what you delete here. Such a highlight comes back with the next change to the book's highlights in Moon+, unless
  Grimmory made the book's highlight file and sees that it is gone here before Moon+ has written to that file.
- **When both sides did something, the later one counts.** A highlight that you change on the phone after you deleted it here comes back here. One that
  you change here after the phone uploaded that it is gone stays, and goes back to Moon+ with *Grimmory to Moon+* on. That goes by the phone's clock and Grimmory's, so a phone
  whose clock is ahead can bring back a highlight that you deleted here right after you had made it there. In a [PDF](#highlights-in-pdfs), the change counts, whichever was later: one that you changed here and then
  deleted on the phone, before the next download, stays, and one that you changed on the phone comes back here if Grimmory hadn't seen that change when you deleted it.
- **In Moon+, a highlight can be gone without a word.** Moon+ says in its file what was deleted, but only until the book is opened there again. After that,
  the highlight is just missing. Grimmory takes that for deleted if the file still has another one of the highlights and bookmarks that it had before, or says that one of them was deleted, or if the missing one was the
  only one. In a PDF, a file that only says what was deleted, and has no highlight or bookmark, counts for no more than these ([why](#highlights-in-pdfs)). Nor do bookmarks count in a PDF: when two or more highlights are
  just missing and only a bookmark is left, the deleted highlights stay here, and can go back to the phone.
- **A phone that lost its highlights doesn't delete yours.** After Moon+ was reset or installed again, its file can have only what you highlighted since. If
  none of two or more highlights and bookmarks that the phone had is left, Grimmory keeps them, and with *Grimmory to Moon+* on sends them to Moon+ again. So when you delete all highlights of a book on the phone, open it again and make a
  new one before Grimmory has looked, the old ones come back once: delete them again. If there was only one, it is deleted: restore it if that was wrong.
  The same goes for what the phone lost before you installed the first version of Grimmory that syncs deletions.
  In a PDF only highlights count, not bookmarks, and they are only sent again with *PDFs: Grimmory to Moon+* on, too.
- **When you delete a highlight on the phone and highlight the same passage again** before you close the book, Moon+ itself deletes the new one the next time that you open the book. With *Grimmory to
  Moon+* on, Grimmory prevents that if it syncs the book before you open it there. If not, but Grimmory saw the new one, it keeps it.
  If you delete the new one as well, and open the book again before Grimmory syncs it, it comes back once: delete it again.
- **When a highlight on the phone starts at the same character as a bookmark or another highlight**, Moon+ itself deletes both the next time that you open the book. If Grimmory has synced
  the book in between, it keeps the highlight and sends it again. If not, it can only take it for deleted: restore it.
- **A highlight that you made here and deleted on the phone right after it got there** can come back once, if Grimmory syncs only after you opened the book on the phone again. Delete it there
  again.
- **With Moon+ on two devices** that sync with the same folder, a device that had the book open can upload its highlights without those that you made on the
  other one meanwhile. Grimmory takes them for deleted. They are in the list, and come back by themselves when the other device uploads its highlights.
  A highlight that you delete here can come back in the same way, if one of the two uploads its highlights without it before the other one has opened the book.
- **The phone deletes it when you open the book there**, or come back to it from another app. If the book was open all the time, Moon+ uploads the highlight once more. Grimmory deletes it
  again, and the history says so a second time.
- **One that shares its first character with a bookmark** or another highlight can't be deleted in Moon+ from here, as Moon+ would delete both. A
  [warning](#warnings) says so. Delete it on the phone.
- **A delete on the phone that Moon+ doesn't upload is undone by Moon+ itself.** That happens when the app is stopped before the book is closed, when the phone has no connection, or when the
  book is closed within one and a half seconds after you came back to it from another app. Moon+'s file still has the highlight then, so it is back on the phone the next time that you open the
  book with a connection. Nothing is deleted here: delete it there again. If the book stayed open on the phone all the time, it can also go by itself the next time that you open it, on both sides.

### Recently deleted by sync

The book's page lists, below the sync history, the highlights that sync deleted in the last 30 days, here or in Moon+, with their notes. The linked user and admins see it, and only when
there are any, also while Moon+ sync is off. **Restore** makes the highlight anew here, with its text, note, color and style. With *Grimmory to Moon+* on, Moon+ gets it, too, as a new one, in a PDF only with *PDFs: Grimmory to Moon+* on. It leaves the list then, as
one does whose passage you highlighted again yourself, once both sides have that.

Nothing can be restored in a dry run, nor when there is another highlight at the same place here by now. What you deleted on both sides yourself isn't listed.

## Sync all and the background sync

**Sync all**, under **Linked books** in the settings, links Moon+'s new books and then syncs every linked one, much as **Sync now** on
its page does: Moon+'s position comes here, or Grimmory's goes there where that is the news and *exact position in Moon+* is on. It
goes on in the background, one book after the other, and the settings say how far it is. It syncs the books' [highlights](#how-highlights-are-synced), too, in the directions that are on. It also makes up for what was missed
while Google Drive couldn't be reached or Grimmory was restarted.

- **The background sync** does the same at an interval. It is off by default. The first run is within a minute after it is turned
  on or Grimmory was started, unless all books were synced less than an interval ago. **Sync all** starts the interval anew.
- **All books are synced once** also when *Sync progress*, *Moon+ to Grimmory*, *Grimmory to Moon+*, *PDFs: Grimmory to Moon+*, *Create highlight files*, one of the two switches for deleting or *Enable Moon+ sync* is turned on, and
  when the connection changes while sync and one of the first three are on.
- Books that the linked user can't open are left out, and so are formats that Moon+ sync doesn't know.
- **A place that was only opened here isn't sent**, unlike with **Sync now**, and doesn't win over Moon+'s, although it was saved
  later. That goes for a book that was opened at the place of a Kobo, of KOReader or of another of its files. If Moon+'s isn't newer
  than that, nothing is done until you read on, or press **Sync now**. If you stopped at a picture in KOReader, [another picture can be sent](#how-progress-is-synced) before you open the book here. In the first sync of a book you are asked instead, if the two are more than 1% apart.
- **A place that you had read here before**, and that couldn't be sent yet, is sent also when you opened the book there again, but only
  if Moon+'s hasn't changed since.
- **A page that you turned in the last three minutes** isn't sent either: that is on its way anyway.
- **Grimmory can't tell opening from reading** when it was restarted in those minutes, or when the book wasn't linked yet or *Sync
  progress* was off then. So when you turn sync on, a book that you only opened here lately can count as read later than on the
  phone if the two places are within 1%, see [the rules](#the-rules): a **dry run** first shows it.
- It never starts books in Moon+ that aren't linked yet: that takes reading on in them here, or a highlight. One that is linked but has no position
  file yet, because there was no spare file, or a highlight started it, gets it, unless it waits for its download.
- A position that would be left alone is left alone here, too, and becomes a [warning](#warnings).
- A book that fails stops no other. When Moon+'s folder can't be used at all, the run ends early, and the next one tries again.
- Turning **Dry run** off ends a run that is still going on, so that none goes on for real by itself. Press **Sync all** to start it again.

## Warnings

The linked user and admins are told what is wrong with sync, without reloading the page. Nobody else sees any of it.

| Where | What | It goes away |
|---|---|---|
| **Home page**, a red banner | Something keeps every book from syncing: the key file is missing or refused, the folder can't be reached or isn't shared, or Google gave no answer after several tries. Or syncing all books broke off for another reason. For admins it links to the settings. | With the next sync that reaches the folder, of any book. The other kind once all books were synced again. |
| **A book's card**, a triangle, also where the books of a series share one card in a list of books. Not on the cards of the *Series* page | The book has one of the warnings below. | With them. |
| **The book's page**, at the top | Its last sync failed, or Grimmory's position wasn't sent because its place in Moon+ isn't known, or no device ID could be borrowed. Not when Grimmory only has a percentage, as after a Kobo or KOReader. **Sync now** tries again. | With the next sync that works. One about sending your position stays when you only open the page, as that doesn't send it. After an outage there can be both: Moon+'s position couldn't be read, and yours not sent. |
| **The book's page**, at the top | Moon+'s highlights couldn't be read, or not be brought here. Not for single ones that were left out: those are in the history. | With the next sync of its highlights that works. |
| **The book's page**, at the top | Grimmory's highlights couldn't be sent to Moon+: mostly because the folder is only shared as **Viewer**, or Google Drive couldn't be reached. | With the next sync of its highlights that works. |
| **The book's page**, at the top | Highlights wait for Moon+'s highlight file, see [To Moon+](#to-moon). | With the next sync after Moon+ made the file, or Grimmory made it, once *Create highlight files* is on (not for a PDF). With that on, it stays when the file or the position file was deleted in Google Drive, or another book has the name that the phone gave this one, see [there](#highlight-files-that-grimmory-makes). |
| **The book's page**, at the top | A highlight wasn't sent, or not deleted in Moon+, because a bookmark or another highlight starts at the same character there. | With the next sync after you deleted one of the two in Moon+. If the one in the way is on both sides, delete it in both, unless deleting is synced. |
| **The book's page**, at the top | Moon+'s position wasn't taken over. The two buttons choose a side, see [the rules](#the-rules). | When you choose, or read on here. Also when you read on in Moon+, unless it was the first sync of the book: then it asks again. |
| **Settings, Warnings** | All of these in one list. | With them. |

When a sync fails that you started yourself, a message says so at once: opening a book or its page, **Sync now**, reading in a book
and closing it, or making, changing or deleting a highlight, or restoring one. When Moon+'s folder can't be used, only the red banner says so after a highlight, as long as
*Sync progress* is on. If the highlight was to [start the book in Moon+](#highlight-files-that-grimmory-makes), the message comes, too. **Sync all** and
the background sync give no such message, only warnings.

In a dry run only failures are warnings, not what it would leave alone or couldn't send. The last are in the history. While sync is
off, or the linked user can't open a book, its warnings are hidden, and so are those about progress or highlights while these are off.

To check: rename the key file on the server for a moment, or stop sharing the folder, and open a linked book's page. The message, the
banner and the triangle appear. Undo it and open the page again: they are gone.

## Which books are linked

A Moon+ book is linked to the **file** in Grimmory that has **exactly the same name**, extension included. Letter case, spaces and
accents count: a book that isn't linked is better than one linked to the wrong file. Only EPUB, MOBI, AZW3 and PDF files are linked.

If no file has that name, it can also be the one that Moon+ gives a download from [Grimmory's catalog](#books-from-grimmorys-catalog-opds).

One more thing is ignored: a number at the end of the name on the phone, as in `Dune_230.epub` for Grimmory's `Dune.epub`. But
only while nothing says that it is another volume: not when Grimmory has a `Dune_230.epub` itself (also if the linked user
can't open it, or its file is missing just now), and not when Moon+'s folder has a `Dune.epub` too, whichever was read last.

Grimmory sees Moon+'s Drive folder, not the phone: a book is there once it was opened and closed in Moon+, or started here, and its `.po` or
`.an` can stay after the book was taken off the phone. If such a leftover keeps a book from being linked, delete it in
Google Drive.

**Mind books that are numbered like that themselves.** When Grimmory only has `Naruto.epub` and Moon+'s folder only
`Naruto_2.epub`, volume 2 is taken for a copy of volume 1. Once Grimmory has a `Naruto_2.epub` or the folder a
`Naruto.epub`, that link is undone the next time books are linked.

- When several books that the linked user can open have a file of that name, or would get it as a download, none is linked, and **Linked books** says why. When one book has several,
  in different folders or as downloads, the one that Moon+ is known to have downloaded is taken, or else the primary file, or the oldest.
- When Moon+'s folder has several numbered copies of one file, the one read last is linked, also when another was linked before.
  A link by the exact name stays while Moon+ has the file. One by the name of a download gives way to it: when the phone has both, the file
  with exactly the name of Grimmory's is linked. Unless Grimmory knows that Moon+ has downloaded the book: then the download is linked, see [Books you start here](#books-you-start-here).
- When the linked user can't open any book with a file of that name, nothing is linked, unless their Moon+ is known to have downloaded another one under it.
- A link stays when the title or the authors change, when Grimmory renames the file, and when a watched library sees it being renamed.
  Renamed while Grimmory isn't watching, the file comes back as a new book with the next scan, without its link.
- A link goes when the file in Grimmory is deleted or its content is replaced from outside Grimmory. Metadata that
  Grimmory writes into the file doesn't count. A file that is overwritten in place is noticed at the next scan of the library, and only if its size changed by a kilobyte or more, or when Grimmory
  writes into it. A book whose file is missing keeps its link, unseen, until books are linked the next time: if the file
  is back before that, it is linked as it was. Deleting a book in Grimmory removes its link at once.
- A link rests, and nothing is synced, while Moon+'s file is missing or the linked user can't open the book. In some
  cases Grimmory makes the file when you read on or highlight here, see [Books you start here](#books-you-start-here) and
  [Highlight files that Grimmory makes](#highlight-files-that-grimmory-makes).

Books are linked by themselves:

- when you open a book's page, or the book in Grimmory's reader. The reader doesn't wait for it. If Moon+ has the book by now, it is linked and synced
  right away. **A book isn't started in Moon+ by opening it**: that takes reading on in it, see [Books you start here](#books-you-start-here),
  or, with *Create highlight files* on, [highlighting in it](#highlight-files-that-grimmory-makes).
- about 2 minutes after you last highlighted in it here, or read in it with *exact position in Moon+* on for its format, or a few seconds after you closed
  the reader, if you read for at least half a minute.
- all at once when sync is turned on, when the connection changes, and by **Sync all** and the background sync.

So a book that you opened and closed on the phone is linked the next time that you open it here. This looks only for books that have anything to
sync, by the switches, and that the linked user can open. A dry run links books, too. If Google Drive can't be reached, a [warning](#warnings) says so, and it is
tried again the next time. A highlight in a book that Moon+ doesn't have waits without a warning: the page says *Not linked*.
With [*Create highlight files*](#highlight-files-that-grimmory-makes) on, it starts the book there instead, or waits until Moon+ [downloads it](#books-you-start-here): then the page says *Not in Moon+ yet*.

The book's page shows its link and the name of Moon+'s file. To link a book that wasn't, give its file in Grimmory exactly the name it has on
the phone, then open its page, or press **Sync all**. Press it also after fixing a connection that didn't work when sync was turned on, and
for books that **Linked books** says Grimmory was changing at the time.

### Books from Grimmory's catalog (OPDS)

Moon+ can download books from Grimmory's OPDS catalog. It doesn't take over the name of the file, but makes one of the title and the authors:
`The Man in the High Castle - Philip K. Dick.epub`, also when the file here is `The Man in the High Castle - Philip K. Dick (1992).epub`. Grimmory
knows that rule, so there is nothing to rename.

- **What the name leaves out:** quotes and apostrophes, brackets, commas, colons, `&`, `!`, `?` and the like, and the blanks next to `&`, quotes and `<` `>`:
  *Pride & Prejudice* becomes `PridePrejudice`. Several authors are put together without anything in between.
- **By the title and authors now, or when it was downloaded.** Grimmory remembers which files the Moon+ of a user downloaded and what it called them, so you can
  change both afterwards. It has to be an OPDS account of the linked user.
- **The download gets the place and the highlights** that the book has, right after it, whatever an older copy on the phone is called: see [Books you start here](#books-you-start-here).
- **Two editions with the same title and authors** get the same name, and so do titles that only differ in what is left out. If Moon+ downloaded one of them since
  Grimmory remembers that, it is that one. Otherwise Grimmory can't tell which one the phone has, so neither is linked. Give one of them
  another title, or the phone's file exactly the name of Grimmory's, and press **Sync all**: opening the book looks again only after 10 minutes.
- **The last download counts.** When you download another edition with the same name, Moon+ writes over the first one, and Grimmory links the new one. If it was linked before, by an older copy on the
  phone, that happens right after the download, and it gets its own place, or you are asked if you had opened the first one on the phone. If it wasn't, and you had started the
  first one here, and never opened it on the phone, it only happens once you opened and closed the new one there and open it here. Until then, Moon+
  can offer the first one's place in the new one: answer *Cancel*.
- **A file with exactly the name always wins**, when the book is linked. A link that is there stays, also when such a file is added later. When one edition is called `Dune - Frank Herbert.epub` here, it is linked also when the one that Moon+
  downloaded, and gave that name, was `Dune - Frank Herbert (1992).epub`. It gets the other one's place then. Rename the first one here, or give the other
  one another title, before you download it.
- **AZW3 files can't be used this way:** Moon+ takes them for DjVu files, by the type that the catalog gives them. Copy them to the phone, or download another format.
- In the phone's browser, a download should keep the name that it has here. That is by Grimmory's code, and wasn't tried.

## When it doesn't work

[Warnings](#warnings), **Test connection** and **Linked books** say what is wrong. The server's log has the details, in lines starting with
`Moon+ sync:`; which book was linked to what, and why others weren't, is logged at `DEBUG` for
`org.booklore.service.moonsync`.

After a failure Grimmory tries again a few times on its own, waiting longer each time or as long as Google asks. When Google
asks for more than 30 seconds, it gives up and says so.

**Sent, but the phone doesn't ask?** Look at the history of the book: does it say *Sent*? *The service account can only view
this folder* means that it is shared as Viewer. If it was sent, check that Moon+ syncs automatically, that the device ID is
*Grimmory's own*, and that the phone wasn't on that page already.

### A book opens at the wrong place

**Inspect**, on the book's page and next to each book under **Linked books**, shows admins both sides of a linked book as they are right
now, and each step from Moon+'s position to the place in Grimmory. It changes nothing and isn't in the history, so it can be used at any
time, also in a dry run and while *Sync progress* is off. It works for every format that is linked.

Close the book on the phone and in Grimmory first: Moon+ only writes its file then, and Grimmory's reader saves its place when it opens a
book. Then compare the text that the page shows with what the phone shows at the top of the screen, as only the text says for certain
where a place is. Percentages are counted in different ways.

| What you see | What it means |
|---|---|
| *Moon+ now* has another place than the phone | With Grimmory's own device ID, Grimmory sent it, and the phone hasn't gone there. With a *borrowed* one that can't be told from the page: the history says what Grimmory sent, but not what readsync did. Otherwise Moon+ hasn't uploaded its place yet, uploaded an old one again, or doesn't sync by itself: look at the time of the file. |
| The text under *Part … of the chapter* isn't what the phone shows | In Moon+'s web view mode that is always so, as it gives the start of the chapter. Otherwise the file on the phone is another edition, or Moon+ shows it in a way that Grimmory doesn't know. *How Moon+ shows the book* is only assumed until a highlight that you made in Moon+ in the last 365 days confirms it: highlight a passage where the text is off, well into a chapter, in the color that you mostly use there (Grimmory ignores the others, as it can have sent those itself), close the book, and press **Look again**. |
| The text is off by a few words more with every printed page number (such as `Page 12`) in the chapter | Moon+ shows these numbers unless its setting **EPUB page numbers** is off, and Grimmory takes it to be on. A place after such a number is called *not certain* for that reason. Turn the setting on. |
| The text is off in every book, or more and more within a chapter | A setting of Moon+ that changes its text. Grimmory takes **Trim blank space** to be on, until a highlight that you made in the book on the phone in the last 365 days shows that it isn't. It always takes these to be off: **name replacement**, the **conversion between Simplified and Traditional Chinese**, **footnotes in the chapter's text**, **fit image to screen** and **disable CSS**. Neither the history nor a warning says so. On the phone, turn these off. Highlights that you made there while one was on can be on other words then; turning it on again puts that right. Leave **Trim blank space** as it is, and let Grimmory see how it is set by a highlight, as above. **Indent paragraph** is taken to be off as well, but only matters in books that indent with the wide blanks of Chinese and Japanese. |
| The text is off since Moon+ was updated | A new version can count its text in another way, as 11.0 did in three things, and Grimmory can't notice. Highlights that were right before and are left out or on other words now are a sign of it. Turn on **Dry run** until a newer Grimmory names your version under [Checks on a real phone](#checks-on-a-real-phone). |
| That text is right, but *The same text in Grimmory's file* is another one | A mistake in Grimmory. |
| A message instead of the next step | Moon+'s position leads to no exact place, for the reason given. A sync takes over the percentage alone. |
| It says that the file's progress isn't synced | *Sync progress* is off. The steps then only show where Moon+ is; Grimmory stays where it was read here. |
| It says that it is a dry run | A sync writes into the history what it would do, and nothing else. *At the last sync* then has nothing newer than the last real one. |
| It says that *Exact position in Grimmory* is off | A sync only takes over the percentage, and the reader can open some pages off. Turn the switch on for the format, see [Progress](#progress). |
| All steps are right, but *Grimmory now* is somewhere else | The position wasn't taken over, or someone read on here since. The history of the book says which. Under *at the last sync* is what Grimmory remembers to tell what is new on either side. *Last known position* can be one that Grimmory sent. It can also differ from what the file looked at last had, when Moon+ had uploaded an old position again and that was left alone. |
| *Where the reader opens it* | Another EPUB, MOBI or AZW3 file of the book was read last, and the reader opens all of them at that place. |

The highlight file is shown as it is in Moon+'s folder, with the text of your highlights and notes: mind that when you share a picture of the page.

## Checks on a real phone

The sync tests run against an emulated Moon+ (`EmulatedMoonReader` in the backend's tests). Its rules come from the decompiled
Moon+ 10.8 (11.0 syncs by the same rules; where it counts text in another way, Grimmory goes by 11.0) and from device runs; `EmulatedMoonReaderTest` names the source of each. This list holds what the
emulator says and what a phone did, the device ID first. *Not checked* means that only Moon+'s code says so.

The runs were on Moon+ 11.0 on a Galaxy S25, unless it says otherwise: those of 2026-12-23 by hand, those of 2026-12-26 to 2027-01-01 by the tests.

- `just api test-moon-phone-checks` repeats the checks marked **[test]**. The same tests run with the emulator in every build.
- `just api test-moon-phone` plays the progress scenarios with the phone: someone reads by turns there and in Grimmory, and after each
  step both have to be at the same passage, give or take the line at the top of the screen.
- `just api test-moon-phone-highlights` plays the highlight scenarios: someone highlights on the phone, and finds the same passage
  highlighted in Grimmory, or highlights in Grimmory, and finds it on the phone. All of them passed on 2026-12-30 with an EPUB, and on 2026-12-31 with a MOBI and an
  AZW3, but for 4j, which wasn't tried with these. The two in which Grimmory makes the highlight file
  are 4j and 4k below.
- `just api test-moon-phone-places` goes to random places in copies of many books, and highlights there: whether Moon+ has the text that Grimmory says it
  has. See [section 8](#8-random-places-in-many-books).

They only touch the books of a list: `tools/moon-device/test_books.txt`, or the one that `MOON_TEST_BOOKS` names, which the last one needs, for its copies. `tools/moon-device/README.md` says how to connect the phone. After an update of Moon+, run them.

To check something by hand, use only the test books (`tools/moon-device/test_books.txt`), with Moon+'s sync set to automatic. "Write a
`.po`" means having Grimmory push, or uploading a new version of the same file in Drive ("Manage versions"). Don't
delete the file and upload another: Moon+ goes on using the deleted one, in Drive's trash, by its Drive file id, until it hasn't used it
for 10 minutes (`Gdrive.getGdriveFile`; seen on 2026-12-30, when a position went nowhere that way).

### 1. Device ID: does Moon+ take a position that carries its own?

**No.** So *Device ID in written positions* is *Grimmory's own* by default, and that is the setting to keep.

| Positions sent with | Opening the book | Coming back to Moon+ with the book open | "Sync from cloud" |
|---|---|---|---|
| **Grimmory's own** ID | asks; OK goes there | asks; OK goes there | asks; OK goes there |
| the phone's ID (***borrowed***) | nothing happens | nothing happens | asks; OK goes there |

"Coming back" was tried with a position that was there when the book was opened; one that is written while Moon+ is away was only tried
in the emulator.

The phone did the same as the emulator, on 2026-12-23 with files made by hand and on 2026-12-26 with positions that Grimmory's own
code sent. `just api test-moon-phone '' '*DeviceId*'` repeats it, but
for "Sync from cloud" with Grimmory's own ID, which was only tried by hand.

After OK, Moon+ uploads the start of the line that holds the place, as its own. Upright that was up to 62 characters before the place
that was sent (2026-12-27), in landscape up to 118 (2026-12-26). Grimmory allows for 200 before it and 80 after, and doesn't take that for reading.

- **What it does then:** a position that Moon+ ignored stays in Drive until the phone uploads its own again. Grimmory takes that for an old
  place and asks on the book's page.
- **A place that was sent can be written over although nobody reads on.** In the MOBI6 book, Moon+ gave a page 14.7% after turning to it, and
  11.8% once the book was opened again. For that alone it uploads its place again, also on leaving it for another app: over a
  position with the phone's own ID, or after *Cancel*. In the EPUB and the AZW3 book the percentage stayed as it was (2026-12-27).
- **In the emulator** the rule can be turned off (`ignoreOwnDeviceId`); then Moon+ asks in all six cases. That is only there
  because positions that readsync wrote with the phone's ID have been applied in practice, which is not explained.
- **Source:** `Sync.notifyNewCloudPosition`.

### 2. When Moon+ asks to jump

2a to 2g are **[test]**. All on 2026-12-26, with positions that another device wrote.

| # | Do | The emulator says | On the phone | Source |
|---|---|---|---|---|
| 2a | Write a position 80 characters further on in the same chapter. Open. | doesn't ask | same | `ActivityTxt.showHintForCloudPositionSync` |
| 2b | 81 characters further on. | asks | same | same |
| 2c | The same offset in the next chapter. (Another part of the same long chapter counts the same; not checked.) | asks | same | same |
| 2d | PDF: the next page. | asks; OK goes there | same | same |
| 2e | `…*0@0#0:0.0%` while the phone is further on. | doesn't ask and stays where it is | same | same |
| 2f | EPUB: while it asks, force-stop Moon+ and open the book again. | opens at the cloud's position without asking | same | `Sync.notifyNewCloudPosition` saves it first |
| 2g | PDF: the same. | opens at the phone's own page and asks again | same | `ActivityTxt.pdfLoadLastPositionHandler` |
| 2h | Start an EPUB here that the phone never opened, so that Grimmory makes its `.po` from a [spare file](#spare-files). Open. (Not checked with a MOBI book.) | asks; OK goes there | same, by `aBookStartedHere…` of `test-moon-phone` | `ActivityTxt.showHintForCloudPositionSync` |
| 2i | The same with a file that another app added to the folder, also when it signed in as the owner. | not modelled | **doesn't ask**, and makes a second `.po` on closing, by hand | `Gdrive.getGoogleDriveService` asks for `drive.file` only |
| 2j | Start a book here that the phone downloaded from Grimmory's catalog and never opened. Open. | asks; OK goes there | same, 2026-12-28, by `aBookThatThePhoneDownloaded…` of `test-moon-phone`, with a file that Moon+ had downloaded by hand | `NetBookInfo.getDownloadTo` |
| 2k | Download *TEST - Pinocchio's Café & Friends* by Carlo Collodi and J. R. Tolkien from Grimmory's catalog. | `TEST - Pinocchios CaféFriends - Carlo CollodiJ. R. Tolkien.epub` | same, 2026-12-28, by hand | `T.deleteSpecialChar`, `OpdsEntries` |
| 2l | Start a book here that is on the phone, was open there before, and has no `.po` in the folder. Open. | asks; OK goes there | same, 2026-12-31, by `aBookStartedHere…` of `test-moon-phone`, with *Pinocchio*: from the colophon, 0.2%, to chapter 28, 58.3%. That a place far into the book makes no difference is only known from the code, which looks at neither the time nor whether the book was open before | `Sync.notifyNewCloudPosition`, `ActivityTxt.showHintForCloudPositionSync` |
| 2m | Read here in a book that is on the phone under its file's name, then have Moon+ download it from the catalog, so that Grimmory renames the `.po`. Open the download. | asks; OK goes there | same, 2027-01-01, by `aBookThatIsDownloadedAfter…` and, for a book that was read in the older copy before, `aDownloadGoesOnWhere…` of `test-moon-phone`, with a copy of *Pinocchio*: from the cover to chapter 28, 58%. The download itself was the test's | `Gdrive` looks for files by their name, `Sync.notifyNewCloudPosition` |
| 2n | Right after 2m, and within 10 minutes of having it open, open and close the older copy. | not modelled; by the code, writes its place into the renamed file | same, 2027-01-01, with the driver: a minute after the renaming the older copy opened at the place of the renamed file, and three pages on its 60.5% went into that. None was made under the old name | `Gdrive.getGdriveFile` remembers the file's ID |

After 2f the phone may show Moon+'s shelf first: stopped with a book open, it doesn't open that book by itself the next time.

### 3. When Moon+ uploads

| # | Do | The emulator says | On the phone | Source |
|---|---|---|---|---|
| 3a | Close, open and close without moving, within 5 minutes. | the `.po` isn't written again | same, 2026-12-23 | `Sync.uploadCloudPositionFile` |
| 3b | The same, more than 5 minutes after the last upload. | it **is** written again: new modified time, same content | same, 2026-12-23 | same |
| 3c | Force-stop Moon+, open and close without moving, within 5 minutes. | it is written again | same, 2026-12-23 | `Sync.lastUploadedText` isn't kept |
| 3d | A book with notes, more than 10 minutes after Moon+ last synced it (it remembers Drive's file ids that long): delete its `.po` in Drive, open and close without a note change. | both files are written | same, 2026-12-30, by hand | `Sync.dealDownloadedCloudPosition` |
| 3e | Close at a page. Within 5 minutes, write another position, open, answer Cancel, close. | the `.po` keeps the other position | same, 2026-12-26 **[test]** | the 5-minute rule doesn't look at the cloud |

### 4. Notes

4f to 4k are among the scenarios of `just api test-moon-phone-highlights`.

| # | Do | The emulator says | On the phone | Source |
|---|---|---|---|---|
| 4a | Highlight with a two-line note, close, open, delete it, switch to another app and back, change another note, close. | the `.an` has a live record at that place with length 0, the note's first line as note and its second line as text | same, 2026-12-30 **[test]** | `BookDb.deletedNotesToText`, `importNotesFromText` |
| 4b | Write an `.an` whose first line is 100,001 bytes off the book's size. Open. | nothing is imported | same, 2026-12-30 **[test]** | `BookDb.importNotesFromText` |
| 4c | Write an `.an` without one of the phone's highlights. Open. | the highlight stays | same, 2026-12-30 **[test]** | same |
| 4d | Bookmarks → ADD NEW BOOKMARK on a page that has a bookmark. Switch to another app and back. | the new one replaces the old one, and is gone after the switch; the `.an` has the new one live and the old one's `*DELETED*` record | same, 2026-12-30 **[test]** | `ActivityTxt.createBookmark`, `BookDb.importNotesFromText` |
| 4e | Write an `.an` with only `*DELETED*` records and no header. Open. | nothing is deleted | same, 2026-12-30 **[test]** | `BookDb.importNotesFromText` |
| 4f | Change the color of a highlight with a note. Close. | the `.an` has it once, with the new color, the note, and the time of the change | same, 2026-12-27 | `ActivityTxt.doHighlight2`, `BookDb.insertNote` |
| 4g | Write a `*DELETED*` record in the place of one of the phone's highlights, as Grimmory does when it is deleted here. Open, change another highlight, close. | the highlight is gone, also from the `.an` | same, 2026-12-30 | `BookDb.importNotesFromText` |
| 4h | Delete a highlight and close. Open the book again, change another highlight, close. | the `.an` has neither the highlight nor its `*DELETED*` record | same, 2026-12-30 | `ActivityTxt.initExtras`, `BookDb.deletedNotesToText` |
| 4i | Delete a highlight that is in the `.an`, and stop the app before closing the book. Open. | the highlight is back | same, 2026-12-30 | `A.hasNewNoteForUpload`, `BookDb.importNotesFromText` |
| 4j | **Experimental.** With *Create highlight files* on, highlight in Grimmory in a book that the phone never had open, so that Grimmory makes its `.an` from a [spare file](#spare-files). The phone needs the same file: its size may be 100,000 bytes off at most. Open. By `highlightsAreInABookThatThePhoneNeverHadOpen` of `test-moon-phone-highlights`, which takes a copy of the book (`tools/moon-device/README.md`). | the highlight is there | same, 2026-12-30, with its note | `BookDb.importNotesFromText` |
| 4k | **Experimental.** The same in a book that the phone knows, and has no highlights in. By `highlightsNeedNoFileOfMoonsWhenGrimmoryMayMakeIt`. | the highlight is there | same, 2026-12-30, with a file that only had deleted ones | same |

### 5. Display

| # | Do | The emulator says | On the phone | Source |
|---|---|---|---|---|
| 5a | EPUB, with page numbers for the whole book off: close on some page and look at the percent. (With them on, Moon+ writes whole, rounded percents, which the emulator doesn't do.) | cut to one decimal, not rounded | same at the starts of chapters, where the exact value is known: 32.65% is `32.6%`, 0.18% is `0.1%` (Moon+ 10.8). For any other page Moon+ uses the same function, which is also a PDF's | `T.getPercentStr` |
| 5b | WebView mode: read on within a chapter, close. | the `.po` ends in `\|` and the scroll offset, and its text offset is where the chapter was opened, mostly its start | same, 2026-12-26: `7@0#0:5.7%\|3016` | `ActivityTxt.saveLastPostion` |
| 5c | WebView mode: write a position in another chapter ending in `\|3000` (another ID). Open, answer OK, close. | the chapter shows from its top, and the `.po` ends in `\|0` | same, 2026-12-26 | `ActivityTxt.showInWebView` |

### 6. MOBI books

6a and 6b aren't the emulator's rules, but what [mobi-decoding.md](mobi-decoding.md) says of Moon+.
6c and 6d are the scenarios that `just api test-moon-phone` plays with an EPUB, played with these books: give it their names. 6e is the same with `test-moon-phone-highlights`.

| # | Do | Expected | On the phone | Source |
|---|---|---|---|---|
| 6a | Open a joint MOBI6+KF8 file whose halves have different chapter lists, and look at Moon+'s list. | the KF8 half's chapters | same, 2026-12-30, by hand, with a file made for this | libmobi's default; [disassembled] |
| 6b | Alice AZW: highlight the first words after the cover in chapter 0, close, and read the offset in the `.an`. | 1, as the cover isn't in the text that libmobi gives | same, 2026-12-30, by hand | [device: alice-azw `Z0`] |
| 6c | MOBI6 (`TEST - Alices Adventures in Wonderland MOBI.mobi`): read by turns on the phone and in Grimmory. | after each step both are at the same passage, give or take a line; `4@0#1943` is the first word of the page | same, 2026-12-27 | the scenarios, with the emulator |
| 6d | AZW3 (`TEST - Alices Adventures in Wonderland AZW.azw`): the same. Its MOBI6 half has the same text, so this doesn't show which half Moon+ reads, see 6a. | the same | same, 2026-12-27 | same |
| 6e | Both of these books: highlight on the phone and in Grimmory, with notes and colors, change and delete them on either side. | the same passages on both sides, as in an EPUB | same, 2026-12-31 | the scenarios, with the emulator |

### 7. PDFs

2d and 2g say when Moon+ asks. 7a is the scenarios that `just api test-moon-phone` plays with an EPUB, played with a PDF: give it its name.

| # | Do | Expected | On the phone | Source |
|---|---|---|---|---|
| 7a | `TEST - CS FOR DUMMIES.pdf`: read by turns on the phone and in Grimmory. | after each step both are on the same page | same (2026-12-27) | the scenarios, with the emulator |
| 7b | Close the book on pages 1, 4, 23 and the last one, and on page 24 in text reflow mode. | `0:0.2%`, `3:1.1%`, `22:6.8%`, `337:100%`, `23:7.1%` | same (Moon+ 10.8); Grimmory takes them over and sends back the same | [device: `cs-for-dummies-pdf.json`] |
| 7c | Write another page to a PDF whose pages start at different places from the left (`/CropBox`). Open, *OK*. | that page | the page after it, 5 times of 5 in one such PDF (2026-12-28, 2026-12-29); never in four PDFs whose pages are all alike | `ActivityTxt.pdfGotoPage`: it only changes the page of the place at the left edge |
| 7d | Highlight, edit and delete in a PDF on the phone that was downloaded from Grimmory's catalog. Close it with the home button first. | all three in Grimmory | same (2027-01-01, Moon+ 11.0) | the book's history |
| 7e | Edit, delete and add highlights of that PDF in Grimmory, and download it again in Moon+. | the page shows them as they are in Grimmory, none twice; the message on the book's page is gone | same (2027-01-01): Moon+ wrote over its file without asking. A note edited on the phone after that came to Grimmory | the annotations in the PDF on the phone |
| 7f | Delete a highlight in a PDF with several, and close it with the back button at once. Then open it, edit a note, and leave with the home button. | Moon+ can upload the deletion alone, without the others; the next upload has all of them. Grimmory deletes only the one | the two uploads: same (2027-01-01, Moon+ 11.0). Grimmory deleted all of them then. Since the fix (2027-01-02): only the one of 15; the other 14 were back in the file, and none was drawn twice | the `.an` in Drive, and the book's history |

**Not covered:** highlights on pages that the PDF itself turns (`/Rotate`). Highlights are sent by Moon+'s own count of the characters on a page, and that was only checked with two PDFs.

### 8. Random places in many books

Whether both sides are at the same passage in any book, not only in the test books. Checked from 2026-12-28 to 2026-12-29 with 642 files of 472 books, from Project
Gutenberg and from a private library, some of them converted with Calibre: 338 EPUB 2, 140 EPUB 3, 73 AZW3 (KF8), 54 MOBI6, 19 MOBI with both, and 18 PDFs.

**On a computer**, three runs, each with other random places (`just api test-moon-random` and `just reader-cfi pages`):

| What | How many | Result |
|---|---|---|
| Places and highlights in the books' text, both ways | 192,039 | none wrong |
| Pages as Grimmory's reader shows them in Chromium, and highlights on them, to Moon+ | 28,503 | none wrong. Two pages were flagged only because they share a table that is wider than a page |
| Places and highlights from Moon+, opened in Grimmory's reader | 104,620 | all at the right text or picture. For 30 of them the reader counts the page as starting after the place, most in one book whose layout doesn't fit its window |
| Every page of the PDFs, and of six made-up ones, both ways | 9,601 | none wrong |

These runs go by Moon+'s rules as Grimmory has them. Whether Moon+ itself shows the same was checked **on the phone**, with 103 of the files, 23 of them in five places or more
(`just api test-moon-phone-places`): Grimmory sends a place, Moon+ goes there, a passage is highlighted there and another one some pages further on, and Moon+ uploads where it has
them, with their text.

| On the phone | How many | Result |
|---|---|---|
| Places sent, and Moon+'s own place some pages later | 282 | the same passage, but for uncertain ones (below) and one PDF that Moon+ opens a page too far (7c) |
| Highlights | 547 | Moon+ has 527 where Grimmory has them, to the character, and 20 a bit off, all of them uncertain. In Grimmory they are on the same words, as it goes by the text |
| Places that couldn't be checked | 3 | nothing could be highlighted at two pictures; Moon+ never asked to go to a cover. In seven other books something else got in the way, and another place was drawn |

What was found wrong on the way is fixed. Seven of the 282 places were still sent some words off, by an earlier version, at printed page numbers. After that was fixed, such places were
right on the phone.

**Uncertain places.** For about 9 of 100 places Grimmory can't be sure of Moon+'s count, and the history says that the place can be off. Nearly all were right:

| Why | How far off on the phone |
|---|---|
| Printed page numbers in the text, which Moon+'s setting *EPUB page numbers* shows or hides | not at all with the setting on, as here. With it off, a few characters for each number before the place in its chapter |
| **A table in whose first column Moon+ fills up the cells with blanks.** How many depends on the font | in three books 139 to 1,560 characters, so up to a page or two, for all that comes after the table in its chapter |
| A picture that has a line of its own or not, depending on the page's width, or that text goes around | 1 to 4 characters |

**Not covered:**

- 27 of the files aren't supported, and nothing exact is sent for them: of 24 EPUB 3 books Moon+ reads the chapters from the *nav* document, which Grimmory can't do as
  Moon+ does, and three have a table of contents that Moon+ may read in another way.
- Some places have no counterpart: highlights over two files or two chapters, a title that Moon+ itself adds to a chapter, text that Moon+ hides.
- For a page with only a part of a large picture, the reader can name the whole file. If that has a text or another picture, too, no place is sent.
- **The percentages of EPUB and MOBI books** aren't the same on the phone: Moon+ counts in another way. Mostly they were less than a point apart, for one place in ten more
  than 8 points, and 41 at most. That only matters where the percentage is all there is to go by. In PDFs they are the same.
- All of this is one phone, with Moon+ 11.0 and its settings, not in web view mode. Of pages that start with a picture, only three were tried there.

## Drive sandbox

For developers. `just api test-moon-drive-sandbox` runs the Drive code against Google itself, in a folder made for it.
**Never use Moon+'s own folder**; a subfolder of it is fine, as neither Moon+ nor Grimmory looks in there, unless it is `Grimmory spares`. The test writes; it stops
before that when the folder holds any file but its own.

1. Make a new, empty folder in your Google Drive and share it with a service account as **Editor**.
2. Upload a file named `SANDBOX.epub.po` with any text in it. It has to be yours: a service account has no storage of
   its own, so Google lets it change your files but not add new ones to your folder.
3. Set `MOON_SANDBOX_KEY_FILE` (path of the key file) and `MOON_SANDBOX_FOLDER_ID`, and run the command.

`just api test-moon-scenarios-drive-sandbox` plays the scenarios of the emulated Moon+ in the same folder, in about 20 minutes,
but for those that start a book, as that takes a spare file, and those with highlights, as the folder has no `.an` file. The scenarios on the phone cover these.
