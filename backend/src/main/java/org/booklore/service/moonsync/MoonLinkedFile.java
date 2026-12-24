package org.booklore.service.moonsync;

import org.booklore.model.enums.BookFileType;

import java.nio.file.Path;
import java.time.Instant;

/**
 * A book file that is linked and may be synced now: Moon+ sync is on, and the linked user can open the book.
 *
 * @param userId       the linked user
 * @param moonFileName the name of the book's file on the phone
 */
record MoonLinkedFile(long matchId, long userId, long bookId, long bookFileId, BookFileType type, Path path, String moonFileName,
                      Instant matchedAt) {
}
