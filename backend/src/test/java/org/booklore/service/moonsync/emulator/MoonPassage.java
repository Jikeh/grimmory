package org.booklore.service.moonsync.emulator;

/**
 * A stretch of a book's text, by Moon+'s coordinates.
 *
 * @param offset rendered-text offset of the first character in the chunk
 * @param text   the text itself, with {@code \n} for a paragraph break
 */
public record MoonPassage(int chapter, int split, long offset, String text) {
}
