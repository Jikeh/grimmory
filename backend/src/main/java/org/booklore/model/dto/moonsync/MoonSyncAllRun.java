package org.booklore.model.dto.moonsync;

import org.booklore.service.moonsync.store.MoonStoreException;

import java.time.Instant;

/**
 * How far syncing every linked book is, or how it ended.
 *
 * @param done      books that were looked at; fewer than {@code total} when it ended early
 * @param total     0 until new books are linked
 * @param failed    how many of those that were looked at failed
 * @param problem   why Moon+'s folder couldn't be used, which ended it, or null
 * @param unexpected whether something went wrong in Grimmory, which the log has
 * @param dryRun    whether it was one for every book so far: that can be switched meanwhile
 * @param startedAt null when there was none since Grimmory started
 */
public record MoonSyncAllRun(boolean running, int done, int total, int failed, MoonStoreException.Problem problem, boolean unexpected, boolean dryRun,
                             Instant startedAt) {

    public static final MoonSyncAllRun NONE = new MoonSyncAllRun(false, 0, 0, 0, null, false, false, null);

    public static MoonSyncAllRun started(Instant now, boolean dryRun) {
        return new MoonSyncAllRun(true, 0, 0, 0, null, false, dryRun, now);
    }

    /** @param isDryRun as the switch is now. A dry run stays one when it was turned off meanwhile, as it ends then. */
    public MoonSyncAllRun withTotal(int books, boolean isDryRun) {
        return new MoonSyncAllRun(running, done, books, failed, problem, unexpected, dryRun || isDryRun, startedAt);
    }

    public MoonSyncAllRun oneMore(boolean hasFailed, boolean inDryRun) {
        // Before the first book it only says what the switch was, which can have been turned on since.
        return new MoonSyncAllRun(running, done + 1, total, failed + (hasFailed ? 1 : 0), problem, unexpected, inDryRun && (dryRun || done == 0), startedAt);
    }

    public MoonSyncAllRun stoppedBy(MoonStoreException.Problem folderProblem) {
        return new MoonSyncAllRun(running, done, total, failed, folderProblem, unexpected, dryRun, startedAt);
    }

    public MoonSyncAllRun brokenOff() {
        return new MoonSyncAllRun(running, done, total, failed, problem, true, dryRun, startedAt);
    }

    public MoonSyncAllRun ended() {
        return new MoonSyncAllRun(false, done, total, failed, problem, unexpected, dryRun, startedAt);
    }
}
