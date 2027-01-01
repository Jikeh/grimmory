package org.booklore.service.moonsync.position.pdf;

/** A box on a page as Grimmory's PDF reader measures it: in points from the upper left corner of what is shown of the page, before it is turned. */
public record PdfRect(double x, double y, double width, double height) {

    boolean contains(double pointX, double pointY) {
        return pointX >= x && pointX <= x + width && pointY >= y && pointY <= y + height;
    }

    /** The smallest one around both. */
    public PdfRect with(PdfRect other) {
        double left = Math.min(x, other.x);
        double top = Math.min(y, other.y);
        return new PdfRect(left, top, Math.max(x + width, other.x + other.width) - left, Math.max(y + height, other.y + other.height) - top);
    }
}
