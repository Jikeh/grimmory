package org.booklore.service.moonsync.position.pdf;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

/**
 * A highlight to be written into a PDF.
 *
 * @param page    from 0
 * @param boxes   one for each line, at least one
 * @param name    that tells it from others on the page
 * @param color   as {@code 0xRRGGBB}
 * @param opacity from 0 to 1
 * @param note    empty for none
 */
public record PdfMarkup(int page, List<PdfRect> boxes, Style style, String name, int color, double opacity, String note, @Nullable Instant changedAt) {

    public enum Style {
        HIGHLIGHT, UNDERLINE, SQUIGGLY, STRIKETHROUGH
    }
}
