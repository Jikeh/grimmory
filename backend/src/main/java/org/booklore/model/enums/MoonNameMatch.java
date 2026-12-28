package org.booklore.model.enums;

/** How the name of a file on the phone is that of a book file. The better ones come first: a match gives way to a better one. */
public enum MoonNameMatch {
    /** To the letter. */
    EXACT,
    /** It is the name that Moon+ gives the file when it downloads it from Grimmory's OPDS catalog. */
    DOWNLOAD,
    /** Only without the number it ends in. */
    NUMBER_IGNORED
}
