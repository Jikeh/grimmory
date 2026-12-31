package org.booklore.service.moonsync.matching;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;

/**
 * The last time that Moon+ downloaded a book file from Grimmory's catalog.
 *
 * @param moonFileName what it called the file, {@link MoonDownloadName#withoutRandomNumber}
 * @param isRecent     whether it was a short time ago, so that the phone has it by now, whatever Moon+ has read in an older copy. Later, one that Moon+ hasn't uploaded
 *                     anything for can have been cancelled, or be gone from the phone
 * @param olderCopy    what the phone calls the copy that the book was linked to before; null without one
 */
public record MoonDownload(String moonFileName, Instant at, boolean isRecent, @Nullable String olderCopy) {

    /** What was read before the download can be uploaded after it. */
    private static final Duration LATE_UPLOAD = Duration.ofMinutes(10);

    /** Whether someone has read in one of Moon+'s books after this. Not by its highlight file, which can be left from before, as the position file can, too. */
    boolean isBeforeReading(MoonBookFile book) {
        return book.positionModifiedAt() != null && book.positionModifiedAt().isAfter(at.plus(LATE_UPLOAD));
    }
}
