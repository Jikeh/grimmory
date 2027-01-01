package org.booklore.model.dto.moonsync;

import java.time.Instant;

/**
 * How a book file stands with Moon+. Without a match, {@code moonFileName} and {@code matchedAt} are null.
 *
 * @param fileName           the book file's name in Grimmory
 * @param moonFileName       the name of the book's file on the phone
 * @param synced             whether there is something to sync for its format, with the switches as they are
 * @param outdatedHighlights how many highlights of a PDF the phone only gets as they are in Grimmory when Moon+ downloads it again; only for a single book, else 0
 */
public record MoonBookLink(
        long bookId,
        String bookTitle,
        long bookFileId,
        String fileName,
        MoonLinkState state,
        String moonFileName,
        Instant matchedAt,
        boolean synced,
        long outdatedHighlights
) {
}
