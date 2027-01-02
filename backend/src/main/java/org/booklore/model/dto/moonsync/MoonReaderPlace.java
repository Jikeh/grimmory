package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonSyncResult;

import java.time.Instant;

/**
 * Moon+'s position, for Grimmory's reader as it opens a book, or looks again. After an undo it can be Grimmory's own.
 *
 * @param undone       the reader is still at a place that someone went back from on the book's page. This is where Grimmory is instead,
 *                     and nobody looked at Moon+ yet: all but the place itself is null or false
 * @param ask          whether someone is to choose between it and Grimmory's; otherwise Grimmory took it over already
 * @param moonPlace    as Moon+ counts it: {@code chapter@split#offset}, or the page of a PDF, counted from 0
 * @param cfi          null when only the percentage is known, or wanted, and in a PDF
 * @param page         of a PDF, as Grimmory counts it, from 1; null when only the percentage is known, or wanted, and in other books
 * @param chapter      its title, or null when that isn't known
 * @param readAt       when Moon+ saved it
 * @param skipped      why a sync leaves it alone, or null if it doesn't
 * @param grimmoryPercent of the place that the reader opens without it
 * @param readerPlaceKept whether Grimmory is at the reader's place when that is chosen, without the reader saving it once more
 * @param sentToMoon   whether Grimmory's position replaces it when that is chosen
 * @param pagesSentToMoon the same once someone turned a page in the reader, which is saved then
 * @param dryRun       the choice is only written down: nothing is changed
 */
public record MoonReaderPlace(
        boolean undone,
        boolean ask,
        String moonPlace,
        String cfi,
        Integer page,
        Float percent,
        String chapter,
        Instant readAt,
        MoonSyncResult skipped,
        Float grimmoryPercent,
        boolean readerPlaceKept,
        boolean sentToMoon,
        boolean pagesSentToMoon,
        boolean dryRun
) {

    public static MoonReaderPlace afterUndo(String cfi, Integer page, float percent) {
        return new MoonReaderPlace(true, false, null, cfi, page, percent, null, null, null, null, false, false, false, false);
    }
}
