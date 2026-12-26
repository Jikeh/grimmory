package org.booklore.service.moonsync;

import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.enums.BookFileType;

import java.nio.file.Path;
import java.time.Instant;

/**
 * A book file that is linked, or one that is about to be ({@link #notLinkedYet}), and may be synced now: Moon+ sync is on, and the
 * linked user can open the book.
 *
 * @param userId       the linked user
 * @param moonFileName the name of the book's file on the phone
 */
record MoonLinkedFile(long matchId, long userId, long bookId, long bookFileId, BookFileType type, Path path, String moonFileName,
                      Instant matchedAt) {

    /** No match has this ID. */
    private static final long NO_MATCH = 0;

    /** One that isn't linked yet, by the name that Moon+ has to know it by. */
    static MoonLinkedFile notLinkedYet(long userId, BookFileEntity file) {
        return new MoonLinkedFile(NO_MATCH, userId, file.getBook().getId(), file.getId(), file.getBookType(), file.getFullFilePath(), file.getFileName(),
                Instant.now());
    }
}
