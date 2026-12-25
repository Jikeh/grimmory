package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonSyncResult;

import java.time.Instant;

/**
 * Moon+'s position, for Grimmory's reader as it opens a book.
 *
 * @param ask          whether someone is to choose between it and Grimmory's; otherwise Grimmory took it over already
 * @param moonPlace    as Moon+ counts it: {@code chapter@split#offset}
 * @param cfi          null when only the percentage is known, or wanted
 * @param href         the file in the book that {@code cfi} is in, or null
 * @param chapter      its title, or null when that isn't known
 * @param readAt       when Moon+ saved it
 * @param skipped      why a sync leaves it alone, or null if it doesn't
 * @param sentToMoon   whether Grimmory's position replaces it when that is chosen
 * @param dryRun       the choice is only written down: nothing is changed
 */
public record MoonReaderPlace(
        boolean ask,
        String moonPlace,
        String cfi,
        String href,
        Float percent,
        String chapter,
        Instant readAt,
        MoonSyncResult skipped,
        boolean sentToMoon,
        boolean dryRun
) {
}
