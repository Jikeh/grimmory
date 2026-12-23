package org.booklore.model.dto.moonsync;

import org.booklore.service.moonsync.matching.MoonMatchStrategy;

import java.time.Instant;

/**
 * How a book file stands with Moon+. Without a match, everything from {@code moonFileName} on is null.
 *
 * @param fileName     the book file's name in Grimmory
 * @param moonFileName the name of the book's file on the phone
 * @param confidence   how sure the strategy was, from 0 to 1
 */
public record MoonBookLink(
        long bookId,
        String bookTitle,
        long bookFileId,
        String fileName,
        MoonLinkState state,
        String moonFileName,
        MoonMatchStrategy strategy,
        Double confidence,
        Instant matchedAt
) {
}
