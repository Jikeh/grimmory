package org.booklore.service.moonsync.matching;

import java.util.List;
import java.util.Map;

/**
 * What a matching run found.
 *
 * @param found     new matches; one for a book file that had another Moon+ file replaces it
 * @param unmatched the names of Moon+'s books left without a match, and why
 * @param outdated  matches of earlier runs that no longer hold; they have to go before {@code found} is stored
 */
public record MoonMatches(List<MoonMatch> found, Map<String, Reason> unmatched, List<MoonMatch> outdated) {

    public enum Reason {
        /** No book file has this name. */
        NO_CANDIDATE,
        /** Files of several books have this name, and guessing could sync the wrong one. */
        AMBIGUOUS,
        /** Another Moon+ file is the same book file and has the newer position. */
        OLDER_COPY,
        /** The linked user can't open the book file of this name. */
        NO_ACCESS,
        /** Something else in Grimmory was changing the book file it belongs to. */
        BUSY
    }
}
