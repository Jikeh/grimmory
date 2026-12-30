package org.booklore.service.moonsync;

import lombok.extern.slf4j.Slf4j;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.event.HighlightChangedEvent;
import org.booklore.service.event.ReadingSessionEndedEvent;
import org.booklore.service.moonsync.MoonDownloads.MoonDownloadedEvent;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * Syncs a book once nobody has read on in it for a while: the reader saves the place with every page. The same goes for its
 * highlights, once nobody has made, changed or deleted one for a while. And as soon as Moon+ has downloaded the book. A sync that
 * is still to come is lost when the server stops; the next page read makes up for it, and for highlights the next one changed, or
 * opening the book. <b>Sync now</b> does for both. A book that isn't linked yet is only started in Moon+ by the next page read, or
 * highlight made or changed.
 */
@Slf4j
@Component
class MoonReadingListener {

    static final Duration AFTER_LAST_PAGE = Duration.ofMinutes(2);
    static final Duration AFTER_LAST_HIGHLIGHT = Duration.ofMinutes(2);
    /** The reader sends the last page and the end of the session at the same time, so the page can come after it. */
    static final Duration AFTER_SESSION = Duration.ofSeconds(5);

    private record Reading(long userId, long bookId) {
    }

    /** @param firstRead by book file; the places read since only count from there */
    private record Planned(boolean sessionEnded, Map<Long, BookReadEvent> firstRead, ScheduledFuture<?> sync) {
    }

    /** @param isOnlyDeletion whether highlights were deleted since the last sync, and none was made or changed */
    private record PlannedHighlights(boolean isOnlyDeletion, ScheduledFuture<?> sync) {
    }

    private final MoonSyncService moonSync;
    private final TaskScheduler scheduler;
    private final Map<Reading, Planned> planned = new ConcurrentHashMap<>();
    /** Apart from {@link #planned}: a highlight says nothing about where someone reads, and mustn't put off the sync of that. */
    private final Map<Reading, PlannedHighlights> plannedHighlights = new ConcurrentHashMap<>();

    MoonReadingListener(MoonSyncService moonSync, @Qualifier("taskScheduler") TaskScheduler scheduler) {
        this.moonSync = moonSync;
        this.scheduler = scheduler;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onBookRead(BookReadEvent event) {
        plan(new Reading(event.userId(), event.bookId()), event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onSessionEnded(ReadingSessionEndedEvent event) {
        Reading reading = new Reading(event.userId(), event.bookId());
        plan(reading, null);
        plannedHighlights.computeIfPresent(reading, (_, before) -> planHighlights(reading, before, before.isOnlyDeletion(), AFTER_SESSION));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onHighlightChanged(HighlightChangedEvent event) {
        plannedHighlights.compute(new Reading(event.userId(), event.bookId()),
                (reading, before) -> planHighlights(reading, before, event.isDeletion() && (before == null || before.isOnlyDeletion()), AFTER_LAST_HIGHLIGHT));
    }

    /** At once, as whoever downloads a book is about to open it, but without keeping the download waiting. */
    @EventListener
    void onDownloaded(MoonDownloadedEvent event) {
        scheduler.schedule(() -> {
            try {
                moonSync.syncAfterDownload(event.userId(), event.bookId(), event.bookFileId());
            } catch (RuntimeException e) {
                log.error("Moon+ sync: syncing book file {} after its download failed", event.bookFileId(), e);
            }
        }, Instant.now());
    }

    private PlannedHighlights planHighlights(Reading reading, @Nullable PlannedHighlights before, boolean isOnlyDeletion, Duration after) {
        if (before != null) {
            before.sync().cancel(false);
        }
        return new PlannedHighlights(isOnlyDeletion, scheduler.schedule(() -> syncHighlights(reading), Instant.now().plus(after)));
    }

    private void syncHighlights(Reading reading) {
        // First, so that a highlight changed from here on plans another one.
        PlannedHighlights due = plannedHighlights.remove(reading);
        if (due == null) {
            return;
        }
        try {
            moonSync.syncAfterHighlighting(reading.userId(), reading.bookId(), due.isOnlyDeletion());
        } catch (RuntimeException e) {
            log.error("Moon+ sync: syncing the highlights of book {} after a change failed", reading.bookId(), e);
        }
    }

    /** @param read null when a session ended */
    private void plan(Reading reading, @Nullable BookReadEvent read) {
        planned.compute(reading, (_, before) -> {
            Map<Long, BookReadEvent> firstRead = before == null ? new HashMap<>() : new HashMap<>(before.firstRead());
            if (read != null) {
                firstRead.putIfAbsent(read.bookFileId(), read);
            }
            if (before != null && before.sessionEnded() && read != null) {
                return new Planned(true, firstRead, before.sync());
            }
            if (before != null) {
                before.sync().cancel(false);
            }
            Instant at = Instant.now().plus(read == null ? AFTER_SESSION : AFTER_LAST_PAGE);
            return new Planned(read == null, firstRead, scheduler.schedule(() -> sync(reading), at));
        });
    }

    private void sync(Reading reading) {
        // First, so that a page saved from here on plans another one.
        Planned due = planned.remove(reading);
        if (due == null) {
            return;
        }
        try {
            moonSync.syncAfterReading(reading.userId(), reading.bookId(), due.firstRead());
        } catch (RuntimeException e) {
            log.error("Moon+ sync: syncing book {} after reading failed", reading.bookId(), e);
        }
    }
}
