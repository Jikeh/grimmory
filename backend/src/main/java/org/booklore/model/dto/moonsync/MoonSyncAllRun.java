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
 * @param startedAt null when there was none since Grimmory started
 */
public record MoonSyncAllRun(boolean running, int done, int total, int failed, MoonStoreException.Problem problem, Instant startedAt) {

    public static final MoonSyncAllRun NONE = new MoonSyncAllRun(false, 0, 0, 0, null, null);
}
