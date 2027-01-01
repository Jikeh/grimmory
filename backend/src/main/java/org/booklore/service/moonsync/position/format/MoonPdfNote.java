package org.booklore.service.moonsync.position.format;

/**
 * A highlight or a bookmark in a PDF's {@code .an} file ({@code PDFReader.PDFNote}).
 *
 * @param page     from 0
 * @param time     in milliseconds: when it was made, or its note edited last
 * @param start    first character on the page, as Moon+ counts them, from 0
 * @param end      last character, which belongs to it
 * @param color    ARGB
 * @param type     {@link #HIGHLIGHT} and the three after it
 * @param note     with its line breaks
 * @param text     the highlighted text, with {@code \r\n} at the ends of lines
 * @param bookmark its name; empty for a highlight
 */
public record MoonPdfNote(int page, long time, int start, int end, int color, int type, String note, String text, String bookmark) {

    public static final int HIGHLIGHT = 0;
    public static final int UNDERLINE = 1;
    public static final int STRIKETHROUGH = 2;
    public static final int SQUIGGLY = 3;

    public boolean isHighlight() {
        return bookmark.isEmpty() && start >= 0 && end >= start && !text.isBlank();
    }
}
