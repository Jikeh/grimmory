package org.booklore.service.moonsync.matching;

import java.text.Normalizer;
import java.util.Locale;

/** Titles, authors and file names made comparable, as readsync's {@code core/matching.py} does. */
final class TitleText {

    private TitleText() {
    }

    /** Without accents, case, punctuation and repeated spaces; readsync's {@code _normalize}. */
    static String normalize(String text) {
        StringBuilder kept = new StringBuilder();
        foldCase(withoutAccents(text)).codePoints()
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

    /** Before case is folded, as readsync does it: that can turn an accent into a letter, like the iota under {@code ῳ}. */
    private static String withoutAccents(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKD).codePoints()
                .filter(c -> Character.getType(c) != Character.NON_SPACING_MARK)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    /** Python's {@code str.casefold}: by way of upper case, so that {@code ß} and {@code ẞ} equal {@code ss}. */
    private static String foldCase(String text) {
        return toLowerCase(toLowerCase(text).toUpperCase(Locale.ROOT));
    }

    /** Letter by letter: {@link String#toLowerCase} makes a sigma at the end of a word another letter. */
    private static String toLowerCase(String text) {
        return text.codePoints().map(Character::toLowerCase)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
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
