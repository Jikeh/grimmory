package org.booklore.model.enums;

/** How a step of Moon+ sync ended. */
public enum MoonSyncResult {
    APPLIED,
    /** Both sides are at the same place, so there was nothing to change. */
    ALREADY_THERE,
    /** Grimmory's position changed too, or was there first, and is the newer one. */
    GRIMMORY_NEWER,
    /** Left alone: Moon+'s position is more than 5% behind Grimmory's. */
    BACKWARDS,
    /** Left alone: Moon+ was there before and has moved on since, so it uploaded an old position. */
    STALE,
    /** Moon+ has several copies of the book file, and another one is linked. */
    OTHER_COPY,
    /** Moon+'s file doesn't hold a position in a book of this format. */
    UNREADABLE,
    /** See the problem with Moon+'s folder; without one, something went wrong in Grimmory, and the log says what. */
    FAILED
}
