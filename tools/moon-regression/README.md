# Moon+ regression

Runs all that can be tested of Moon+ sync without a phone, in Docker, and sums up at the end. Meant for the end of a larger change, and before
another image is deployed.

```
export MOON_LOCAL_BOOKS=<folder with the test books>
just moon-regression                 # everything, about 25 minutes
just moon-regression unit browser    # only these
```

Up to six layers run at the same time, for which Docker needs about 16 GB of memory. The first run takes longer, as it fills a Gradle cache of 1.3 GB for each of the
volumes `moon-regression-…`.

It goes on after a layer that failed, and then ends with an error. `out/` (git-ignored) has a log for each layer and `summary.txt`. The books of
`tools/moon-device/test_books.txt` all have to be in `MOON_LOCAL_BOOKS`, the very files that the phone's captures are from: some can't be committed, and
without them tests of these captures would be skipped. It stops before the first layer when one is missing.
readsync's source has to be next to this repository, for `harness` and for the books of its own tests.

| Layer | What runs |
|---|---|
| `reader` | Grimmory's reader in Chromium writes down its CFIs in all these books; those of the committed books have to be the committed ones (`tools/reader-cfi`) |
| `unit` | all backend unit tests, with readsync's ported ones, Moon+'s rules in the emulator and the captures from the phone. A Moon+ test that is skipped counts as failed, unless `harness` or `sandbox` runs it or it needs a phone |
| `database` | all backend tests that need MariaDB, which starts with every migration |
| `scenarios` | someone reads and highlights by turns on the emulated Moon+ and in Grimmory, in each of the test books. Those that don't suit a book are skipped, but a book that none suits counts as failed |
| `random` | random places and pages, both ways, also as Grimmory's reader opens and saves them, in the test books. Not in the made-up edge cases, which have what gets no place (`docs/moon-sync/mobi-decoding.md`, "Known gaps"). `MOON_RANDOM_BOOKS` takes a folder of yours instead, without subfolders |
| `harness` | the differential harness, with the MOBI decoder against that of Grimmory's reader (`tools/moon-harness`). `MOON_HARNESS_CORPUS` takes a folder of yours instead |
| `frontend` | typecheck, linters, unit tests and production build of the frontend |
| `browser` | the reader's question where to go on, and what the PDF reader shows and saves of its annotations, in a browser (Playwright) |
| `driver` | the offline tests of `tools/moon-device` |
| `sandbox` | the store and the scenarios against Google Drive, in the folder made for it. Only with `MOON_SANDBOX_KEY_FILE` and `MOON_SANDBOX_FOLDER_ID` (guide, "Drive sandbox"); the summary says so when it didn't run, and that it isn't complete |

What needs Moon+ itself is in `tools/moon-device/README.md`: `just api test-moon-phone-checks`, `test-moon-phone-highlights` and `test-moon-phone`.
