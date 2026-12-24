package org.booklore.service.event;

import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.jspecify.annotations.Nullable;

/**
 * A user's place in a book was saved, by Grimmory's reader or an app. Not published for a place that came from Moon+, nor for
 * KOReader's and Kobo's, whose exact place Grimmory doesn't know. Also when the place is the same as before, as on opening a book.
 *
 * @param before       the place in the file that {@code saved} replaced
 * @param sharedBefore the place that the book's EPUB, MOBI, AZW3 and FB2 files had in common before: that of the one read last,
 *                     where Grimmory's reader opens any of them
 */
public record BookReadEvent(long userId, long bookId, long bookFileId, Place before, Place sharedBefore, Place saved) {

    /**
     * @param position as it is stored
     * @param percent  null when there is no progress
     */
    public record Place(@Nullable String position, @Nullable Float percent) {

        public static final Place NONE = new Place(null, null);

        public static Place of(UserBookFileProgressEntity progress) {
            return new Place(progress.getPositionData(), progress.getProgressPercent());
        }

        public static Place shared(UserBookProgressEntity progress) {
            return new Place(progress.getEpubProgress(), progress.getEpubProgressPercent());
        }
    }
}
