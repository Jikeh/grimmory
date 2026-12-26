package org.booklore.model.dto.moonsync;

import org.booklore.service.moonsync.matching.MoonMatches;
import org.booklore.service.moonsync.store.MoonStoreException;

import java.util.List;

/**
 * Every book linked to Moon+, and Moon+'s books that aren't.
 *
 * @param problem why Moon+'s folder can't be read, or null; {@code unlinked} is empty then
 * @param linking whether books are being linked right now; there is nothing to show until that is done
 * @param spareFiles how many books can still be started in Moon+ from Grimmory; null while that is off, or when it isn't known
 */
public record MoonLinkOverview(List<MoonBookLink> linked, List<UnlinkedMoonBook> unlinked, MoonStoreException.Problem problem,
                               boolean linking, Integer spareFiles) {

    public static final MoonLinkOverview EMPTY = new MoonLinkOverview(List.of(), List.of(), null, false, null);
    public static final MoonLinkOverview LINKING = new MoonLinkOverview(List.of(), List.of(), null, true, null);

    /** @param reason null when the last run didn't get to it, or there was none since Grimmory started */
    public record UnlinkedMoonBook(String moonFileName, MoonMatches.Reason reason) {
    }
}
