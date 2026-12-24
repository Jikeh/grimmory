package org.booklore.service.event;

import org.booklore.model.entity.UserBookFileProgressEntity;
import org.jspecify.annotations.Nullable;

/**
 * A user's place in a book was saved, by Grimmory's reader, an app or KOReader. Not published for a place that came from
 * Moon+, nor for Kobo's, which is only a percentage. Also when the place is the same as before, as on opening a book.
 *
 * @param before the place in the file that {@code saved} replaced
 */
public record BookReadEvent(long userId, long bookId, long bookFileId, Place before, Place saved) {

    /**
     * @param position as it is stored
     * @param percent  null when there is no progress
     */
    public record Place(@Nullable String position, @Nullable Float percent) {

        public static final Place NONE = new Place(null, null);

        public static Place of(UserBookFileProgressEntity progress) {
            return new Place(progress.getPositionData(), progress.getProgressPercent());
        }
    }
}
