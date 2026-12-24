package org.booklore.model.enums;

/** Something to know about a position that was synced all the same. */
public enum MoonSyncNote {
    /** Moon+'s position leads to no exact place in the book, so only the percentage was used. */
    PERCENT_ONLY,
    /** The place can be some characters off, as Moon+'s text isn't certain there. */
    INEXACT
}
