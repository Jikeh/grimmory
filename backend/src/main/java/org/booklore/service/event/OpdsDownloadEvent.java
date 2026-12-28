package org.booklore.service.event;

import org.jspecify.annotations.Nullable;

/**
 * An app downloads a book file from the OPDS catalog.
 *
 * @param userId    whose OPDS account it used
 * @param userAgent what the app calls itself, or null when it doesn't say
 */
public record OpdsDownloadEvent(long userId, long bookFileId, @Nullable String userAgent) {
}
