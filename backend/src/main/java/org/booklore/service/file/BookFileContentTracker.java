package org.booklore.service.file;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.service.event.BookFileReplacedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Every new content of a book file goes through here, to tell one that was replaced from outside from one Grimmory wrote
 * itself.
 *
 * <p>The stored hash alone doesn't: some jobs write the files of a whole library in one transaction, and until its end
 * the others see the old hashes. So what Grimmory writes is remembered here too. Only in memory: a job that a restart
 * ends is rolled back, and its files then count as replaced.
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

    /**
     * Grimmory is about to change the file. What it holds until then can be someone else's, which nobody could tell
     * afterwards.
     */
    public void aboutToWrite(BookFileEntity file) {
        Path path = file.getFullFilePath();
        if (Files.isDirectory(path)) {
            foundOnDisk(file, FileFingerprint.generateFolderHash(path));
        } else if (Files.exists(path)) {
            foundOnDisk(file, FileFingerprint.generateHash(path));
        }
    }

    /** Grimmory changed the file. To be called before anyone else can notice; the caller saves the entity. */
    public void writtenByGrimmory(BookFileEntity file, String hash) {
        written.put(new Content(file.getId(), hash), true);
        file.setCurrentHash(hash);
    }

    /**
     * This is what the file holds on disk now; the caller saves the entity. Publishes a {@link BookFileReplacedEvent} if
     * it held something else before and that isn't Grimmory's doing.
     */
    public void foundOnDisk(BookFileEntity file, String hash) {
        String storedHash = file.getCurrentHash();
        file.setCurrentHash(hash);
        if (storedHash != null && !storedHash.equals(hash) && written.getIfPresent(new Content(file.getId(), hash)) == null) {
            eventPublisher.publishEvent(new BookFileReplacedEvent(file.getId()));
        }
    }
}
