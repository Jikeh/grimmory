package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.format.MoonPosition;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * The places in one book file, as Grimmory's reader and Moon+ each name them. Grimmory's are given as it stores them: a CFI, or the
 * page of a PDF, counted from 1.
 */
interface BookPlaces {

    /**
     * @param href  the file in an EPUB that the place is in; null in other books
     * @param exact false when it can be some words off
     */
    record InReader(String position, @Nullable String href, boolean exact) {
    }

    /**
     * @param key   as {@link MoonPlace#keyOf} gives it
     * @param exact false when it can be some words off
     */
    record InMoon(String key, boolean exact) {
    }

    /** Empty when Moon+'s position leads to no place in the book. */
    Optional<InReader> toReader(MoonPosition moon);

    /**
     * The top of a page of Grimmory's reader; empty when that isn't known in Moon+'s terms.
     *
     * @param last the book's last known position in Moon+, or null: some text is in two of Moon+'s chapters, and stays in the one it was in
     */
    Optional<InMoon> toMoon(String page, @Nullable MoonPosition last);

    /** Whether {@link #toMoon} can give a place at all while Moon+ is at this one. */
    default boolean isSameEdition(MoonPosition moon) {
        return true;
    }

    /** The place with the exact position that is certain for it, or without one when none is. */
    GrimmoryPlace definite(GrimmoryPlace place);

    /** Whether a page of Grimmory's reader shows a place. */
    boolean covers(String page, String position);

    /** How far into the book a place is, as Grimmory's reader counts it; empty when it leads nowhere. */
    OptionalDouble percent(@Nullable String position);

    /** The same as Moon+ gives it with a position, before that is cut to one decimal. */
    double percentInMoon(GrimmoryPlace place);

    /** Whether a place is where Grimmory's reader opens a book that nobody read; empty when that can't be told from it. */
    Optional<Boolean> isAtStart(String position);

    /** What the book calls the chapter that a position of Moon+'s is in, if that is known. */
    Optional<String> chapterTitle(MoonPosition moon);
}
