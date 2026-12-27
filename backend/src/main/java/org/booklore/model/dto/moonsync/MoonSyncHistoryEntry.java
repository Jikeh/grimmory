package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.store.MoonStoreException;

import java.time.Instant;

/**
 * One thing Moon+ sync did with a book file, or decided not to do.
 *
 * @param fileName        the book file's name in Grimmory
 * @param note            null when there is nothing to add
 * @param problem         what was wrong with Moon+'s folder, or null
 * @param moonPlace       Moon+'s position as it counts it: {@code chapter@split#offset}
 * @param grimmoryPercent where Grimmory was before, as the book's page showed it, also when that was another of its files; or what
 *                        was to be sent; null when it had no progress
 * @param incomingPercent where Moon+'s position is in Grimmory, whether it was applied or not; of one sent to Moon+ the
 *                        percentage it says, of one undone the place Grimmory went back to
 * @param highlights      what was done with highlights; null when it is about something else, or failed
 * @param dryRun          only worked out: nothing was changed
 */
public record MoonSyncHistoryEntry(
        long id,
        Instant createdAt,
        long bookId,
        String bookTitle,
        long bookFileId,
        String fileName,
        MoonSyncDirection direction,
        MoonSyncKind kind,
        MoonSyncResult result,
        MoonSyncNote note,
        MoonStoreException.Problem problem,
        String moonFileName,
        String moonPlace,
        Float grimmoryPercent,
        Float incomingPercent,
        MoonHighlightChanges highlights,
        boolean dryRun
) {
}
