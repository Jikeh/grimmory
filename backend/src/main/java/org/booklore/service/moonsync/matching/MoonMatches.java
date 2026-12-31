package org.booklore.service.moonsync.matching;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a matching run found.
 *
 * @param found       new matches; one for a book file that had another Moon+ file replaces it
 * @param unmatched   the names of Moon+'s books left without a match, and why
 * @param otherCopies which book file each of {@code unmatched} is a copy of, for those left out for {@link Reason#OTHER_COPY}
 * @param unforeseen  the book files of {@code found} that have a download's name which Grimmory couldn't tell before Moon+ had it, as it is cut,
 *                    or another file's, too. So none could be made for them
 * @param undone      matches of earlier runs that no longer hold; they have to go before {@code found} is stored
 */
public record MoonMatches(List<MoonMatch> found, Map<String, Reason> unmatched, Map<String, Long> otherCopies, Set<Long> unforeseen, List<MoonMatch> undone) {

    public enum Reason {
        /** No book file has this name, or would get it when Moon+ downloads it. */
        NO_CANDIDATE,
        /** Files of several books the linked user can open have this name, or would get it when Moon+ downloads them, and guessing could sync the wrong one. */
        AMBIGUOUS,
        /** Another Moon+ file comes first: the one that Moon+ downloaded last, the one without the number, the one matched before, or the copy read last. */
        OTHER_COPY,
        /** Grimmory made it to start its book, or gave it this name for a download, but Moon+ only reads the book under another name so far. It can hold Moon+'s own bookmarks. */
        LEFT_OVER,
        /** The linked user can't open the book file of this name, or it is gone from the disk. */
        NO_ACCESS,
        /** Something else in Grimmory was changing the book file it belongs to. */
        BUSY
    }
}
