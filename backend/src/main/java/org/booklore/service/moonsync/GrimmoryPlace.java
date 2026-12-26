package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.entity.MoonSyncStateEntity;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;

/**
 * Grimmory's position.
 *
 * @param cfi     null when only the percentage is known; also for anything else that is stored in its place
 * @param percent null when there is no progress
 */
record GrimmoryPlace(@Nullable String cfi, @Nullable Float percent, @Nullable Instant readAt) {

    static final GrimmoryPlace NONE = new GrimmoryPlace(null, null, null);
    /** Where the reader opens a book that nobody read. */
    static final GrimmoryPlace UNREAD = new GrimmoryPlace(null, 0f, null);

    static GrimmoryPlace of(UserBookFileProgressEntity progress) {
        return progress.getProgressPercent() == null ? NONE
                : new GrimmoryPlace(cfiOrNull(progress.getPositionData()), progress.getProgressPercent(), progress.getLastReadTime());
    }

    /** Where Grimmory was when both sides were last compared. */
    static GrimmoryPlace of(MoonSyncStateEntity state) {
        return new GrimmoryPlace(cfiOrNull(state.getGrimmoryPosition()), state.getGrimmoryPercent(), null);
    }

    static GrimmoryPlace of(BookReadEvent.Place place) {
        return of(place, null);
    }

    static GrimmoryPlace of(BookReadEvent.Place place, @Nullable Instant readAt) {
        return place.percent() == null ? NONE : new GrimmoryPlace(cfiOrNull(place.position()), place.percent(), readAt);
    }

    /** Where the file was when it was last only opened. */
    static GrimmoryPlace opened(MoonBookMatchEntity match) {
        return new GrimmoryPlace(match.getOpenedPosition(), match.getOpenedPercent(), null);
    }

    /** Where Grimmory was before something was done. */
    static GrimmoryPlace before(MoonSyncHistoryEntity entry) {
        return new GrimmoryPlace(cfiOrNull(entry.getGrimmoryPosition()), entry.getGrimmoryPercent(), null);
    }

    /** An early version of readsync stored Moon+'s own position here, and KOReader's places can be far off. */
    private static @Nullable String cfiOrNull(@Nullable String position) {
        return position != null && position.startsWith("epubcfi(") && !EpubCfi.isFromKoreader(position) ? position : null;
    }

    /** The same page saved by the reader, whenever that was. */
    boolean isExactly(GrimmoryPlace other) {
        return Objects.equals(cfi, other.cfi) && Objects.equals(percent, other.percent);
    }

    boolean exists() {
        return percent != null;
    }
}
