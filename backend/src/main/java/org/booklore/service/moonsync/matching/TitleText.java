package org.booklore.service.moonsync.matching;

import java.text.Normalizer;
import java.util.Locale;
import java.util.stream.Collectors;

/** Titles, authors and file names made comparable, as readsync's {@code core/matching.py} does. */
final class TitleText {

    private TitleText() {
    }

    /** Without accents, case, punctuation and repeated spaces; readsync's {@code _normalize}. */
    static String normalize(String text) {
        StringBuilder kept = new StringBuilder();
        foldCase(Normalizer.normalize(text, Normalizer.Form.NFKD)).codePoints()
                .filter(c -> isWordCharacter(c) || isSpace(c))
                .forEach(kept::appendCodePoint);
        return collapseSpaces(kept.toString());
    }

    /**
     * A file name without case and repeated spaces. readsync only ignores case; Grimmory's naming patterns collapse
     * spaces, so the same book can have one space here and two on the phone.
     */
    static String fileNameKey(String fileName) {
        return collapseSpaces(foldCase(fileName));
    }

    /** Python's {@code str.casefold}: upper case first, so that {@code ß} equals {@code ss}. */
    private static String foldCase(String text) {
        return text.toUpperCase(Locale.ROOT).codePoints()
                .map(Character::toLowerCase)
                .mapToObj(Character::toString)
                .collect(Collectors.joining());
    }

    private static String collapseSpaces(String text) {
        StringBuilder result = new StringBuilder();
        boolean pendingSpace = false;
        for (int c : text.codePoints().toArray()) {
            if (isSpace(c)) {
                pendingSpace = !result.isEmpty();
                continue;
            }
            if (pendingSpace) {
                result.append(' ');
                pendingSpace = false;
            }
            result.appendCodePoint(c);
        }
        return result.toString();
    }

    /** What {@code \w} matches in Python: letters, every kind of number and the underscore, but no combining marks. */
    private static boolean isWordCharacter(int c) {
        int type = Character.getType(c);
        return Character.isLetter(c) || c == '_'
                || type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
    }

    private static boolean isSpace(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }
}
