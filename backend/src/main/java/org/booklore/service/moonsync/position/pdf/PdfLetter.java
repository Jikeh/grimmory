package org.booklore.service.moonsync.position.pdf;

/**
 * A glyph of a page's content, in the order in which the content has them, blanks included.
 *
 * @param text     what it stands for: more than one character for a ligature that the font spells out
 * @param x        where it starts, from the left of the page as it is read
 * @param width    how far it moves on
 * @param baseline from the top
 * @param size     of its font
 */
public record PdfLetter(String text, double x, double width, double baseline, double size) {

    boolean isBlank() {
        return text.chars().allMatch(PdfPageText::isBlank);
    }
}
