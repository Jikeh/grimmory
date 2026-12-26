package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.store.MoonStoreException;

/**
 * That a book's sync just failed, for whoever started it.
 *
 * @param book         its title, or the name of its file
 * @param problem      what is wrong with Moon+'s folder, or null
 * @param moonFileName the name of the book's file on the phone
 */
public record MoonSyncFailure(
        long bookId,
        String book,
        MoonSyncDirection direction,
        MoonSyncResult result,
        MoonStoreException.Problem problem,
        String moonFileName
) {

    public static MoonSyncFailure of(MoonSyncHistoryEntry entry) {
        String title = entry.bookTitle();
        return new MoonSyncFailure(entry.bookId(), title == null || title.isBlank() ? entry.fileName() : title, entry.direction(), entry.result(),
                entry.problem(), entry.moonFileName());
    }
}
