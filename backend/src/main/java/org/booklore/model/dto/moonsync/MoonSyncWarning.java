package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.service.moonsync.store.MoonStoreException;

import java.time.Instant;

/**
 * Something that is wrong with Moon+ sync. What says which book it is about is null when that is every book.
 *
 * @param fileName  the book file's name in Grimmory
 * @param result    what came of the book's sync
 * @param problem   what is wrong with Moon+'s folder, or null
 * @param createdAt since when
 */
public record MoonSyncWarning(
        long id,
        MoonWarningKind kind,
        Long bookId,
        String bookTitle,
        Long bookFileId,
        String fileName,
        MoonSyncResult result,
        MoonStoreException.Problem problem,
        Instant createdAt
) {
}
