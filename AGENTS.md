# AGENTS.md

Guidance for AI coding agents working in this repository.

## Agent skills

### Issue tracker

Issues and specs live as local markdown files under `.scratch/<feature>/` (kept out of git). See `docs/agents/issue-tracker.md`.

### Triage labels

Default five-role vocabulary (needs-triage, needs-info, ready-for-agent, ready-for-human, wontfix), recorded as a `Status:` line in each issue file. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `CONTEXT.md` + `docs/adr/` at the repo root. See `docs/agents/domain.md`.

### Real-device Moon+ testing

To check Moon+ Reader behaviour on the user's phone, use the driver in `tools/moon-device/`: read its
`PLAYBOOK.md` first (safety rules, working loop, known traps), then `README.md` for the commands.

### Moon+ emulator

Sync scenarios run against an emulated Moon+ (`EmulatedMoonReader`, backend tests, package `moonsync.emulator`) over an
in-memory `MoonStore`: `just api test-moon-emulator`. A rule changes only with a decompiled or device source, named in its
test. What a phone has confirmed and what not: "Checks on a real phone" in `docs/moon-sync/switches-guide.md`.

Reading by turns in Moon+ and Grimmory, both checked to be at the same passage, or page of a PDF: `just api test-moon-scenarios` with the
emulated Moon+; `just api test-moon-phone`, `test-moon-phone-highlights` and `test-moon-phone-checks` with Moon+ itself (see `tools/moon-device/README.md`).

### Moon+ sync settings and Drive

What every Moon+ setting does, how books are linked and how to connect: `docs/moon-sync/switches-guide.md`; keep it
current when a switch changes. Database tests: `just api test-moon-database`. Against Google Drive itself, in a folder
made for it and never Moon+'s own: `just api test-moon-drive-sandbox`.

### Everything at once

`just moon-regression` runs every automated layer of the Moon+ sync tests in Docker and sums up (`tools/moon-regression/README.md`). Stopping readsync
for good: `docs/moon-sync/retiring-readsync.md`.

### Differential harness against readsync

readsync was not reliable itself, so it is no benchmark: what counts is Moon+ on the phone, its decompiled code, and Grimmory's
reader in Chromium. To see where the Java Moon+ position library differs from readsync, use `tools/moon-harness/` (read its
`README.md`): `just harness run` builds readsync from its source tree in Docker, runs both sides on the same
inputs and fails on any difference.

### Random places in many books

After changing the code that converts positions or highlights (`position/`), run it over many books: `just api test-moon-random` and
`just reader-cfi pages`, which has Grimmory's own reader in Chromium take part (`tools/reader-cfi/README.md`, "Pages"). What real books seldom have, such as hidden text
next to pictures where a chapter ends, is in `RandomMarkupTest`: add a kind of element there rather than another single case. On the phone:
`just api test-moon-phone-places` (`tools/moon-device/README.md`, "Random places on the phone").

### The CFIs of Grimmory's reader

`tools/reader-cfi/` (read its `README.md`) runs the reader's own code in headless Chromium and writes down the CFIs it
makes in EPUB and MOBI books; `ReaderCaptureTest` and `MobiReaderCaptureTest` check the Java CFI code against them.
After changing the default styles or layout of the reader (`style.service.ts`, `reader-state.service.ts`), change them in `pages.mjs`, too.
After changing `frontend/src/assets/foliate`, rerun `just reader-cfi fixtures`, compare `just reader-cfi selections` (its README), and rerun `just harness run`, whose reference for
MOBI books is the reader's `mobi.js`.

### The user's running Grimmory instance

To look at real data or exercise the API of the user's own Grimmory (`http://grimmory.jikeh.lan`), use
`tools/grimmory-api/` (read its `README.md`). It uses the user's own account: reads are unrestricted,
writes are refused unless they target a book in the **TEST** library. The API spec is at `/api/openapi.json` on the
instance (`grimmory_api.py endpoints <text>` searches a cached copy); public docs: https://grimmory.org/api/.
