package org.booklore.service.moonsync.position.epub;

import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * A text without what can differ between Moon+ and Grimmory's reader for one passage: blanks, as only Moon+ has line breaks
 * between paragraphs, the characters that show nothing, what marks a picture, the line that Moon+ draws for an {@code <hr>}, and
 * letter case. Knows where each of its characters was.
 *
 * <p>For comparing only, like readsync's {@code normalize_text}, which keeps one blank for several: a passage over two
 * paragraphs is another text to it in each app.
 */
public final class HighlightText {

    /** Moon+'s line break in its files. readsync wrote it into the texts of Grimmory's highlights as it is. */
    private static final Pattern LINE_BREAK = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE);

    private final String visible;
    private final int[] places;

    private HighlightText(String visible, int[] places) {
        this.visible = visible;
        this.places = places;
    }

    static HighlightText of(String text) {
        return of(text, false);
    }

    /** Of the reader, where such a line is a character of the book, as in a drawing in a book on programming. */
    static HighlightText inReader(String text) {
        return of(text, true);
    }

    private static HighlightText of(String text, boolean withDrawnLines) {
        StringBuilder visible = new StringBuilder(text.length());
        int[] places = new int[text.length()];
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isVisible(c) && (withDrawnLines || c != MoonRender.HR_CHARACTER)) {
                places[visible.length()] = i;
                visible.append(Character.toLowerCase(c));
            }
        }
        return new HighlightText(visible.toString(), Arrays.copyOf(places, visible.length()));
    }

    /**
     * The same for two highlights of one passage. The sign that ends a sentence is left out at the end: of one passage, Moon+'s
     * highlight can lack it where Grimmory's has it (readsync found two).
     */
    public static String key(String text) {
        return key(text, false);
    }

    /**
     * As {@link #key}, for a highlight of Moon+'s among its others, and for a text that is nothing but such lines. Hashes of it are kept in the database, so it has to stay as it is: it has
     * the lines that Moon+ draws, too.
     */
    public static String keyInMoon(String text) {
        return key(text, true);
    }

    private static String key(String text, boolean withDrawnLines) {
        String visible = of(LINE_BREAK.matcher(text).replaceAll(" "), withDrawnLines).visible;
        return visible.length() > 1 && ".!?".indexOf(visible.charAt(visible.length() - 1)) >= 0 ? visible.substring(0, visible.length() - 1) : visible;
    }

    String visible() {
        return visible;
    }

    /** Where the character at an offset in {@link #visible} is in the text. */
    int placeOf(int offset) {
        return places[offset];
    }

    static boolean isVisible(char c) {
        return !Character.isWhitespace(c) && !Character.isSpaceChar(c) && c != MoonRender.OBJECT_REPLACEMENT && Character.getType(c) != Character.FORMAT;
    }
}
