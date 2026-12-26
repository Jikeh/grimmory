package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.jspecify.annotations.Nullable;

/**
 * Moon+'s position in Grimmory's terms.
 *
 * @param place null when it leads to no exact place in the book
 */
record MoonPlace(MoonPosition.Epub position, @Nullable ReaderPosition place, double percent) {

    /** In characters. Closer than this, Moon+ doesn't even ask whether to go to a place ({@code ActivityTxt.showHintForCloudPositionSync}). */
    private static final int NEARBY = 80;
    /**
     * In characters. Sent to a place, Moon+ goes to the line that holds it and then uploads the start of that line. On a phone
     * in landscape that was up to 118 characters before it. A small font or a tablet makes lines longer, but a page is longer still.
     */
    private static final int LONGEST_LINE = 200;

    /** Without its percentage, which Moon+ gives differently for the same place. */
    static String keyOf(MoonPosition.Epub position) {
        return chunkOf(position) + position.offset();
    }

    private static String chunkOf(MoonPosition.Epub position) {
        return position.chapter() + "@" + position.split() + "#";
    }

    /** Whether Moon+ gives this position when it is at the point. */
    static boolean isNearby(MoonPoint point, MoonPosition.Epub position) {
        return point.chapter() == position.chapter() && point.split() == position.split() && canBeGivenFor(point.offset(), position.offset());
    }

    private static boolean canBeGivenFor(long offset, long givenByMoon) {
        return givenByMoon >= offset - LONGEST_LINE && givenByMoon <= offset + NEARBY;
    }

    /** @param key as {@link #keyOf} gives it */
    static boolean isNearby(String key, MoonPosition.Epub position) {
        String chunk = chunkOf(position);
        return key.startsWith(chunk) && canBeGivenFor(Long.parseLong(key.substring(chunk.length())), position.offset());
    }

    String key() {
        return keyOf(position);
    }
}
