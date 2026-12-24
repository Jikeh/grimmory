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
    /**
     * Left alone: Moon+ was there before and has moved on since, so it uploaded an old position. To Moon+: Grimmory is back
     * where it was before it took over Moon+'s position, so its reader was opened before that and saved its old place.
     */
    STALE,
    /** Moon+ has several copies of the book file, and another one is linked. */
    OTHER_COPY,
    /** Not sent: the exact place in Moon+ isn't known, and a percentage alone would send the phone back to its old place. */
    UNRESOLVABLE,
    /** Not sent: a device ID is to be borrowed from a position Moon+ wrote, and there is none. */
    NO_DEVICE_ID,
    /** Moon+'s file doesn't hold a position in a book of this format. */
    UNREADABLE,
    /** See the problem with Moon+'s folder; without one, something went wrong in Grimmory, and the log says what. */
    FAILED
}
