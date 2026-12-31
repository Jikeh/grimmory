package org.booklore.service.moonsync.matching;

import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * A book file of Grimmory that one of Moon+'s books may be.
 *
 * @param primary        whether it is its book's primary file
 * @param accessible     whether the linked user can open it; if not, it is never matched, but no other file gets its place
 * @param fileName       its own name, extension included
 * @param downloadNames  what Moon+ calls it when it downloads it from Grimmory's catalog, {@link MoonDownloadName#withoutRandomNumber}:
 *                       by its title and authors now, and when it was last downloaded
 * @param downloadedAs   the one of them that it was last downloaded as; null when it never was, as far as Grimmory knows
 * @param justDownloaded whether that was a short time ago, so that the phone has it by now. Later, Moon+ has to have written something for it to say so
 */
public record GrimmoryBookFile(long bookFileId, long bookId, boolean primary, boolean accessible, String fileName, Set<String> downloadNames,
                               @Nullable String downloadedAs, boolean justDownloaded) {
}
