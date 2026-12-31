package org.booklore.service.moonsync.matching;

import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * A book file of Grimmory that one of Moon+'s books may be.
 *
 * @param primary       whether it is its book's primary file
 * @param accessible    whether the linked user can open it; if not, it is never matched, but no other file gets its place
 * @param fileName      its own name, extension included
 * @param downloadNames what Moon+ calls it when it downloads it from Grimmory's catalog, {@link MoonDownloadName#withoutRandomNumber}:
 *                      by its title and authors now, and when it was last downloaded. And the name of the copy that it was linked to before that
 * @param download      the last one, by one of these names; null when it never was downloaded, as far as Grimmory knows
 */
public record GrimmoryBookFile(long bookFileId, long bookId, boolean primary, boolean accessible, String fileName, Set<String> downloadNames,
                               @Nullable MoonDownload download) {

    /** Null when it never was downloaded, as far as Grimmory knows. */
    public @Nullable String downloadedAs() {
        return download == null ? null : download.moonFileName();
    }
}
