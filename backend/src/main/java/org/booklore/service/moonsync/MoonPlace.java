package org.booklore.service.moonsync;

import org.booklore.service.moonsync.BookPlaces.InReader;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.jspecify.annotations.Nullable;

import java.util.OptionalDouble;

/**
 * Moon+'s position in Grimmory's terms.
 *
 * @param place null when it leads to no exact place in the book
 */
record MoonPlace(MoonPosition position, @Nullable InReader place, double percent) {

    /** In characters. Closer than this, Moon+ doesn't even ask whether to go to a place ({@code ActivityTxt.showHintForCloudPositionSync}). */
    private static final int NEARBY = 80;
    /**
     * In characters. Sent to a place, Moon+ goes to the line that holds it and then uploads the start of that line. On a phone
     * in landscape that was up to 118 characters before it. A small font or a tablet makes lines longer, but a page is longer still.
     */
    private static final int LONGEST_LINE = 200;

    /**
     * With Grimmory's own percentage of the place, or else Moon+'s.
     *
     * @param place null when it leads to no exact place in the book
     * @param book  null when that can't be read
     */
    static MoonPlace of(MoonPosition position, @Nullable InReader place, @Nullable BookPlaces book) {
        OptionalDouble here = book == null || place == null ? OptionalDouble.empty() : book.percent(place.position());
        // At the end Moon+ says 100% on a page whose start isn't quite there, and only 100% makes the book read.
        double percent = here.isPresent() && position.percent() < 100 ? here.getAsDouble() : position.percent();
        return new MoonPlace(position, place, Math.round(Math.min(percent, 100) * 10) / 10.0);
    }

    /** Without its percentage, which Moon+ gives differently for the same place: {@code chapter@split#offset}, or a PDF's page. */
    static String keyOf(MoonPosition position) {
        return switch (position) {
            case MoonPosition.Epub epub -> chunkOf(epub) + epub.offset();
            case MoonPosition.Pdf pdf -> String.valueOf(pdf.page());
        };
    }

    static String keyOf(MoonPoint point) {
        return point.chapter() + "@" + point.split() + "#" + point.offset();
    }

    /** What Moon+ would write at a place. */
    static MoonPosition positionAt(String key, String deviceId, double percent) {
        return switch (MoonPosition.parse(deviceId + "*" + key + ":0.0%")) {
            case MoonPosition.Epub epub -> MoonPosition.epub(deviceId, epub.chapter(), epub.split(), epub.offset(), percent, null);
            case MoonPosition.Pdf pdf -> MoonPosition.pdf(deviceId, pdf.page(), percent, null);
        };
    }

    private static String chunkOf(MoonPosition.Epub position) {
        return position.chapter() + "@" + position.split() + "#";
    }

    private static boolean canBeGivenFor(long offset, long givenByMoon) {
        return givenByMoon >= offset - LONGEST_LINE && givenByMoon <= offset + NEARBY;
    }

    /**
     * Whether Moon+ gives this position when it is at a place. In a PDF that is only the page itself: Moon+ asks about any other.
     *
     * @param key as {@link #keyOf} gives it
     */
    static boolean isNearby(String key, MoonPosition position) {
        if (!(position instanceof MoonPosition.Epub epub)) {
            return key.equals(keyOf(position));
        }
        String chunk = chunkOf(epub);
        return key.startsWith(chunk) && canBeGivenFor(Long.parseLong(key.substring(chunk.length())), epub.offset());
    }

    /** Where Moon+ opens a book for the first time. A page can be a large part of a short PDF. */
    boolean isFirstPageOfPdf() {
        return position instanceof MoonPosition.Pdf pdf && pdf.page() == 0;
    }

    String key() {
        return keyOf(position);
    }
}
