package org.booklore.model.dto.moonsync;

public enum MoonLinkState {
    LINKED,
    NOT_LINKED,
    /** Linked, but Moon+'s file has gone from the folder, so nothing is synced until one matches again. */
    MOON_FILE_MISSING,
    /** The linked user can't open the book, so nothing is synced while that is so. */
    NO_ACCESS,
    /** Linked, but Moon+'s folder can't be read right now. */
    FOLDER_UNAVAILABLE
}
