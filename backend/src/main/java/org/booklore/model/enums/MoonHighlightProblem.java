package org.booklore.model.enums;

/** Why a highlight didn't come to the other side. */
public enum MoonHighlightProblem {
    /**
     * Grimmory's file has another text there than Moon+'s highlight, and that one nowhere near, or several times: it can be another
     * edition. To Moon+: Moon+ shows another text there than Grimmory's highlight has.
     */
    OTHER_TEXT,
    /**
     * It goes over two files of the book, which one in Grimmory can't, or over two parts of Moon+'s, which one there can't. Or no
     * places are known in the chapter, or in the whole book.
     */
    NO_PLACE,
    /** Its text or note is longer than Grimmory keeps. */
    TOO_LONG,
    /** Several highlights in Grimmory can be the same one, or several in Moon+ can be the one in Grimmory. */
    AMBIGUOUS,
    /** Moon+ has another highlight of exactly the same passage, and Grimmory has only one of each. */
    SAME_PLACE,
    /** To Moon+: a bookmark or another highlight starts at the same character there, and of two such Moon+ loses one or both. Or in a PDF, there is one within it, or with the same text on that page. */
    OCCUPIED,
    /** Grimmory's own highlights in this PDF are from its former reader, and can't be changed one by one. */
    OLD_FORMAT
}
