package org.booklore.model.enums;

/** Why a highlight of Moon+'s didn't come to Grimmory. */
public enum MoonHighlightProblem {
    /** Grimmory's file has another text there, and this one nowhere near, or several times: it can be another edition. */
    OTHER_TEXT,
    /** It goes over two files of the book, which one in Grimmory can't, or Moon+'s chapter can't be told or read. */
    NO_PLACE,
    /** Its text or note is longer than Grimmory keeps. */
    TOO_LONG,
    /** Several highlights in Grimmory can be the same one, or several in Moon+ can be the one in Grimmory. */
    AMBIGUOUS,
    /** Moon+ has another highlight of exactly the same passage, and Grimmory has only one of each. */
    SAME_PLACE
}
