package org.booklore.service.event;

import org.booklore.model.entity.UserBookFileProgressEntity;
import org.jspecify.annotations.Nullable;

import java.util.Optional;

/**
 * A user's place in a book was saved, by Grimmory's reader or KOReader. Not published for a place that came from Moon+, nor
 * for Kobo's, which is only a percentage. Also when the place is the same as before, as on opening a book.
 *
 * @param positionBefore the place in the file that this one replaced, as it was stored
 * @param percentBefore  null when there was no progress in the file
 */
public record BookReadEvent(long userId, long bookId, long bookFileId, @Nullable String positionBefore, @Nullable Float percentBefore) {

    /** @param before the progress in the file, before the new place is written to it */
    public static BookReadEvent of(long userId, long bookId, long bookFileId, Optional<UserBookFileProgressEntity> before) {
        return new BookReadEvent(userId, bookId, bookFileId, before.map(UserBookFileProgressEntity::getPositionData).orElse(null),
                before.map(UserBookFileProgressEntity::getProgressPercent).orElse(null));
    }
}
