package org.booklore.model.dto.moonsync;

import java.time.Instant;

/**
 * How a book file stands with Moon+. Without a match, {@code moonFileName} and {@code matchedAt} are null.
 *
 * @param fileName     the book file's name in Grimmory
 * @param moonFileName the name of the book's file on the phone
 */
public record MoonBookLink(
        long bookId,
        String bookTitle,
        long bookFileId,
        String fileName,
        MoonLinkState state,
        String moonFileName,
        Instant matchedAt
) {
}
