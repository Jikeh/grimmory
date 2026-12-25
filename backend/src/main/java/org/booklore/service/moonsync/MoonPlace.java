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

    /**
     * In characters. Sent to a place, Moon+ goes to the line that holds it and then uploads the start of that line; closer
     * than this it doesn't even ask ({@code ActivityTxt.showHintForCloudPositionSync}).
     */
    private static final int NEARBY = 80;

    /** Without its percentage, which Moon+ gives differently for the same place. */
    static String keyOf(MoonPosition.Epub position) {
        return chunkOf(position) + position.offset();
    }

    private static String chunkOf(MoonPosition.Epub position) {
        return chunkOf(position.chapter(), position.split());
    }

    private static String chunkOf(int chapter, int split) {
        return chapter + "@" + split + "#";
    }

    static boolean isNearby(MoonPoint point, MoonPosition.Epub position) {
        return isNearby(chunkOf(point.chapter(), point.split()) + point.offset(), position);
    }

    /** @param key as {@link #keyOf} gives it */
    static boolean isNearby(String key, MoonPosition.Epub position) {
        String chunk = chunkOf(position);
        return key.startsWith(chunk) && Math.abs(Long.parseLong(key.substring(chunk.length())) - position.offset()) <= NEARBY;
    }

    String key() {
        return keyOf(position);
    }
}
