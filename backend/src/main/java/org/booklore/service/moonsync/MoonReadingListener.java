package org.booklore.service.moonsync;

import lombok.extern.slf4j.Slf4j;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.event.ReadingSessionEndedEvent;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * Syncs a book once nobody has read on in it for a while: the reader saves the place with every page. A sync that is
 * still to come is lost when the server stops; the next page read or <b>Sync now</b> makes up for it.
 */
@Slf4j
@Component
class MoonReadingListener {

    static final Duration AFTER_LAST_PAGE = Duration.ofMinutes(2);
    /** The reader sends the last page and the end of the session at the same time, so the page can come after it. */
    static final Duration AFTER_SESSION = Duration.ofSeconds(5);

    private record Reading(long userId, long bookId) {
    }

    private record Planned(boolean sessionEnded, ScheduledFuture<?> sync) {
    }

    private final MoonSyncService moonSync;
    private final TaskScheduler scheduler;
    private final Map<Reading, Planned> planned = new ConcurrentHashMap<>();

    MoonReadingListener(MoonSyncService moonSync, @Qualifier("taskScheduler") TaskScheduler scheduler) {
        this.moonSync = moonSync;
        this.scheduler = scheduler;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onBookRead(BookReadEvent event) {
        plan(new Reading(event.userId(), event.bookId()), false);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onSessionEnded(ReadingSessionEndedEvent event) {
        plan(new Reading(event.userId(), event.bookId()), true);
    }

    private void plan(Reading reading, boolean sessionEnded) {
        planned.compute(reading, (_, before) -> {
            if (before != null && before.sessionEnded() && !sessionEnded) {
                return before;
            }
            if (before != null) {
                before.sync().cancel(false);
            }
            Instant at = Instant.now().plus(sessionEnded ? AFTER_SESSION : AFTER_LAST_PAGE);
            return new Planned(sessionEnded, scheduler.schedule(() -> sync(reading), at));
        });
    }

    private void sync(Reading reading) {
        // First, so that a page saved from here on plans another one.
        planned.remove(reading);
        try {
            moonSync.syncAfterReading(reading.userId(), reading.bookId());
        } catch (RuntimeException e) {
            log.error("Moon+ sync: syncing book {} after reading failed", reading.bookId(), e);
        }
    }
}
