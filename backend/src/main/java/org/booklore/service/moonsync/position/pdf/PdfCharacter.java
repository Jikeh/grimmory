package org.booklore.service.moonsync.position.pdf;

/** A character of a page's text as PDFium gives it, with its box in points from the lower left corner. */
public record PdfCharacter(int code, double left, double bottom, double right, double top) {
}
