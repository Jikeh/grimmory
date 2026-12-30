# Retiring readsync

For the admin who has used readsync to sync Moon+ and now lets Grimmory do it. Two programs that write the
same positions and highlights undo each other's work, so only one of them may run. What Grimmory's switches do is in the
[switches guide](switches-guide.md).

## Ready to stop it?

As long as readsync runs, keep **Dry run** on in Grimmory, and turn it on *before* any other switch: some of them sync every linked book right away.
Set readsync to manual only, so that it writes nothing between two looks at what Grimmory would do: `SCHEDULER_ENABLED=false` in its `docker-compose.yml`, and
then `docker compose up -d`. Only restarted, it keeps the old setting.

**Delete no highlights in Grimmory** until readsync is stopped and Dry run is off. In a dry run Grimmory doesn't write down what was deleted, and readsync looks for that only
after it has copied what is in Moon+, so either can bring such a highlight back. If one comes back, delete it again once Dry run is off.

If Grimmory writes already, go on with [Stop it](#stop-it) now, and come back to this list after that.

- [ ] `just moon-regression` passed, `sandbox` included (`tools/moon-regression/README.md`).
- [ ] The tests with Moon+ on the phone passed (`tools/moon-device/README.md`), and "Checks on a real phone" in the guide says so.
- [ ] **Test connection** in Grimmory works, and doesn't warn that the account can only view the folder.
- [ ] **Linked books** has the books that readsync synced. It matched by title and author, too, and Grimmory only
      [by the name of the file](switches-guide.md#which-books-are-linked).
- [ ] With Dry run on, the switches are on for what readsync did, as far as its `config.yaml` had it on: *Sync progress*, *Exact position in Grimmory* and
      *in Moon+*, *Moon+ to Grimmory*, *Grimmory to Moon+*, and the two for deleting.
- [ ] After **Sync all**, the sync history has nothing that you wouldn't want.

**What changes:** highlights bring their notes along, in both directions, and a new color alone is synced, too. There are no Telegram messages: Grimmory has
[warnings](switches-guide.md#warnings) instead. Files ending in `.prc` aren't synced, as Grimmory doesn't know them. Nothing is taken over from readsync's database:
the first sync recognizes the highlights that are on both sides already.

## Stop it

1. **Settle what waits there.** Approve or restore what is on its page */delete-candidates*. Grimmory doesn't know of it.
2. **Stop the container and remove it**, in the folder with readsync's `docker-compose.yml`:

   ```
   docker compose down
   ```

   Only stopped, it is one click away from running again. Its settings and its database stay in the folder.
   `SCHEDULER_ENABLED=false` isn't enough: **Sync now** on its page still writes.
3. **Look for others:** `docker ps -a` lists none named readsync, on the server and on any computer where it was tried, and none runs there without Docker
   (`python -m readsync`).
4. **Back up Grimmory's database.**
5. **Turn off Dry run** in Grimmory, if it was on, and press **Sync all**.

## Make sure that only Grimmory writes

readsync can't write without its two keys. Take both away, so that it can't when someone starts it again:

- [ ] **Google.** Find out which service account each one uses: Grimmory's is shown by **Test connection**, readsync's is the `client_email` in its key file.
  - Two accounts: remove readsync's from the sharing of Moon+'s folder in Google Drive.
  - The same one: leave the sharing alone. Add another JSON key to the same service account for Grimmory, and give it to the server (guide, "Set up the
    connection", 3). See that **Test connection** works, and then delete readsync's key in the Google Cloud console.
- [ ] **Grimmory.** Change the password of the user that readsync signed in as. Don't delete that user: readsync synced their progress and highlights, which
      would be deleted with them, and it is mostly the linked user of Moon+ sync.
- [ ] **The tools of this repository** may use the same: `MOON_DRIVE_SA_JSON` in `tools/moon-device/.env` and `MOON_SANDBOX_KEY_FILE` the key,
      `GRIMMORY_CREDENTIALS_FILE` of `tools/grimmory-api` the password in readsync's `.env`. Give them the new ones, in files outside readsync's folder.

Then check, after a few days of reading on both sides:

- [ ] In Google Drive, the details of some books' `.po` and `.an` files, under *Activity*, only name you, which is Moon+, and Grimmory's service account.
- [ ] Each change by the service account has an entry in the book's **sync history** in Grimmory from the same minute. The device number in a `.po` file
      doesn't show it: readsync wrote the phone's.
- [ ] No position or highlight came back that was changed or deleted before.

## Clean up

After a few weeks without trouble:

- [ ] Delete readsync's folder on the server, with `state/`, `secrets/` and `.env`, and its image.
- [ ] If its Telegram bot is for nothing else, delete it with BotFather. The token can be in `docker-compose.yml` in plain text.
- [ ] Keep the source code next to this repository as long as the tests are wanted: `just harness run` builds readsync from there, and some unit tests use its
      books.

## Going back

Turn off *Enable Moon+ sync* in Grimmory first, then start readsync again. If you took its keys away, it needs new ones. What Grimmory has sent to Moon+ stays, and
readsync reads it. Its database is from the day it was stopped, so it can take a highlight that was deleted since for one that someone deleted just now: turn off
`auto_approve_delete_candidates` in its `config.yaml` before you start it, and look at */delete-candidates* before you approve any.
