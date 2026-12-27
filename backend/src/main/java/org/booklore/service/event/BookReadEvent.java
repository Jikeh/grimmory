package org.booklore.service.event;

import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.jspecify.annotations.Nullable;

/**
 * A user's place in a book was saved, by Grimmory's reader or an app. Not published for a place that came from Moon+, nor for
 * KOReader's and Kobo's, whose exact place Grimmory doesn't know. Also when the place is the same as before, as on opening a book.
 *
 * @param before       the place in the file that {@code saved} replaced
 * @param sharedBefore the place that the book had for files like this one before: of an EPUB, MOBI, AZW3 or FB2 file, that of the one read
 *                     last, where Grimmory's reader opens any of them; of a PDF, its page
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

        /**
         * The book's place for files of a type. A PDF's percentage alone is none: it can be that of another file, which was read last.
         * {@link #NONE} for comics and audiobooks, whose places aren't synced with Moon+.
         */
        public static Place shared(UserBookProgressEntity progress, BookFileType type) {
            if (BookFileType.WITH_SHARED_PLACE.contains(type)) {
                return new Place(progress.getEpubProgress(), progress.getEpubProgressPercent());
            }
            return type == BookFileType.PDF && progress.getPdfProgress() != null
                    ? new Place(String.valueOf(progress.getPdfProgress()), progress.getPdfProgressPercent()) : NONE;
        }
    }
}
