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
 * @param sharedBefore the place that Grimmory's reader opened the file at before: of an EPUB, MOBI, AZW3 or FB2 file, that of the one
 *                     read last, as they have it in common; of a PDF, the book's place for PDFs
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

        /** Where Grimmory's reader opens a book's files of a type. {@link #NONE} for comics and audiobooks, which no other app is synced with. */
        public static Place shared(UserBookProgressEntity progress, BookFileType type) {
            if (BookFileType.WITH_SHARED_PLACE.contains(type)) {
                return new Place(progress.getEpubProgress(), progress.getEpubProgressPercent());
            }
            return type == BookFileType.PDF
                    ? new Place(progress.getPdfProgress() == null ? null : String.valueOf(progress.getPdfProgress()), progress.getPdfProgressPercent()) : NONE;
        }
    }
}
