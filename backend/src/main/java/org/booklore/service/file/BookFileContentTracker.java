package org.booklore.service.file;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.service.event.BookFileReplacedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Tells a book file that was replaced from outside from one Grimmory wrote itself.
 *
 * <p>Grimmory stores the hash of what it writes, so an own change usually looks like none. But some jobs write the files
 * of a whole library in one transaction, and until its end the others see the old hashes. So what such a job writes is
 * remembered here too. Only in memory: a job that a restart ends is rolled back, and its files then count as replaced.
 */
@Component
@RequiredArgsConstructor
public class BookFileContentTracker {

    /** Longer than any job takes. */
    private static final Duration KEEP = Duration.ofDays(1);

    private final ApplicationEventPublisher eventPublisher;

    private final Cache<Content, Boolean> written = Caffeine.newBuilder().maximumSize(100_000).expireAfterWrite(KEEP).build();

    private record Content(Long bookFileId, String hash) {
    }

    /** Grimmory changed the file. To be called right after, before anyone else can notice. */
    public void writtenByGrimmory(BookFileEntity file, String hash) {
        written.put(new Content(file.getId(), hash), true);
    }

    /**
     * The file on disk isn't what was stored. Publishes a {@link BookFileReplacedEvent} if that is someone else's doing.
     *
     * @param storedHash null when none was known, so nothing can be said to have changed
     */
    public void contentChanged(BookFileEntity file, String storedHash, String hash) {
        if (storedHash != null && !storedHash.equals(hash) && written.getIfPresent(new Content(file.getId(), hash)) == null) {
            eventPublisher.publishEvent(new BookFileReplacedEvent(file.getId()));
        }
    }
}
