package org.booklore.service.moonsync.matching;

import java.util.Locale;
import java.util.regex.Pattern;

/** The parts of a book file's name as Moon+ keeps it. */
final class MoonFileNames {

    /** The number some copies of a book carry on the phone, e.g. {@code _107}. */
    private static final Pattern COPY_NUMBER = Pattern.compile("_\\d+$");

    private MoonFileNames() {
    }

    static String withoutCopyNumber(String stem) {
        return COPY_NUMBER.matcher(stem).replaceFirst("");
    }

    /** {@code Dune_230.epub} as {@code Dune.epub}. */
    static String fileNameWithoutCopyNumber(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? withoutCopyNumber(fileName) : withoutCopyNumber(fileName.substring(0, dot)) + fileName.substring(dot);
    }

    /** Lower case and without the dot; empty when there is none. */
    static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
