package org.booklore.service.moonsync.matching;

import java.util.List;
import java.util.Map;

/**
 * What a matching run found.
 *
 * @param found     new matches; one for a book file that had another Moon+ file replaces it
 * @param unmatched the names of Moon+'s books left without a match, and why
 */
public record MoonMatches(List<MoonMatch> found, Map<String, Reason> unmatched) {

    public enum Reason {
        /** No book file of this format is alike enough. */
        NO_CANDIDATE,
        /** Several are about as alike, and guessing could sync the wrong book. */
        AMBIGUOUS,
        /** Another Moon+ file is the same book file and has the newer position. */
        OLDER_COPY,
        /** The book file most like it belongs to another Moon+ file, by its name or from an earlier run. */
        ALREADY_LINKED,
        /** The linked user can't open the book file most like it. */
        NO_ACCESS,
        /** Something else in Grimmory was changing the book file it belongs to. */
        BUSY
    }
}
