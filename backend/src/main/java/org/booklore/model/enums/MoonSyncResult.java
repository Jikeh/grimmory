package org.booklore.model.enums;

/** How a step of Moon+ sync ended. */
public enum MoonSyncResult {
    APPLIED,
    /** Both sides are at the same place, so there was nothing to change. */
    ALREADY_THERE,
    /** Grimmory's position or highlight changed too, or was there first, and is the newer one. */
    GRIMMORY_NEWER,
    /** Not sent: a highlight that was changed in Grimmory changed in Moon+, too, and later. It stays there as it is. */
    MOON_NEWER,
    /**
     * Left alone: Moon+ is back at the start of the book, as after a reset, and Grimmory is well into it. Or Moon+ is behind and had opened the
     * book without knowing Grimmory's place.
     */
    BACKWARDS,
    /**
     * Left alone: Moon+ and Grimmory are well apart, and neither knew the other's place when someone read on there, so it is for them to say which one counts, or to read
     * on in Grimmory. Until they do, any other place of Moon+'s is, too.
     */
    APART,
    /**
     * Left alone: Moon+ was there before and has moved on since, so it uploaded an old position. To Moon+: Grimmory is back
     * where it was before it took over Moon+'s position, so its reader was opened before that and saved its old place.
     */
    STALE,
    /** Someone chose Grimmory's position over the one of Moon+'s that was left alone. */
    KEPT,
    /** Someone brought Grimmory back to where it was before it took over Moon+'s position. */
    UNDONE,
    /** Moon+ has several copies of the book file, and another one is linked. */
    OTHER_COPY,
    /** Not sent: the exact place in Moon+ isn't known, and a percentage alone would send the phone back to its old place. */
    UNRESOLVABLE,
    /** Not sent: a device ID is to be borrowed from a position Moon+ wrote, and there is none. */
    NO_DEVICE_ID,
    /** Not sent: Moon+ has no highlight file of the book yet, or one without anything in it but deleted notes. */
    NO_MOON_FILE,
    /** Moon+'s file doesn't hold a position in a book of this format. */
    UNREADABLE,
    /** See the problem with Moon+'s folder; without one, something went wrong in Grimmory, and the log says what. */
    FAILED;

    /** Whether a position of Moon+'s was left alone that someone may have wanted. */
    public boolean isLeftAlone() {
        return this == BACKWARDS || this == APART || this == STALE;
    }

    /** Whether something is wrong, and it wasn't decided against. */
    public boolean isFailure() {
        return this == FAILED || this == UNREADABLE;
    }
}
