package org.booklore.service.file;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.service.event.BookFileReplacedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every new content of a book file goes through here, to tell one that was replaced from outside from one Grimmory wrote
 * itself.
 *
 * <p>The stored hash alone doesn't: some jobs write the files of a whole library in one transaction, and until its end
 * the others see the old hashes. So what Grimmory writes is remembered here too. Only in memory: a job that a restart
 * ends is rolled back, and its files then count as replaced.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BookFileContentTracker {

    /** Longer than any job takes. */
    private static final Duration KEEP = Duration.ofDays(1);

    private final ApplicationEventPublisher eventPublisher;

    private final Cache<Content, Boolean> written = Caffeine.newBuilder().maximumSize(100_000).expireAfterWrite(KEEP).build();

    /** The files Grimmory is writing right now, which can take several steps, and how many jobs are at it. */
    private final Map<Long, Integer> writing = new ConcurrentHashMap<>();

    private record Content(Long bookFileId, String hash) {
    }

    /** What the file, or the folder of an audiobook, holds on disk now; empty when it isn't there or can't be read. */
    public static Optional<String> hashOnDisk(BookFileEntity file) {
        try {
            Path path = file.getFullFilePath();
            if (Files.isDirectory(path)) {
                return Optional.of(FileFingerprint.generateFolderHash(path));
            }
            return Files.exists(path) ? Optional.of(FileFingerprint.generateHash(path)) : Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Can't read book file {} to see what it holds: {}", file.getId(), e.getMessage());
            return Optional.empty();
        }
    }

    /** Lets Grimmory change the file. The change may rename it, if the entity says so afterwards; the caller saves that. */
    public void write(BookFileEntity file, Runnable change) {
        aboutToWrite(file);
        writing.merge(file.getId(), 1, Integer::sum);
        try {
            change.run();
        } finally {
            // Also when it failed, which can be after the first of several steps.
            hashOnDisk(file).ifPresent(hash -> writtenByGrimmory(file, hash));
            writing.computeIfPresent(file.getId(), (_, writers) -> writers == 1 ? null : writers - 1);
        }
    }

    /**
     * Grimmory is about to change the file. What it holds until then can be someone else's, which nobody could tell
     * afterwards.
     */
    public void aboutToWrite(BookFileEntity file) {
        hashOnDisk(file).ifPresent(hash -> foundOnDisk(file, hash));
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
        if (storedHash == null || storedHash.equals(hash) || isGrimmorys(file, hash)) {
            return;
        }
        // Grimmory may have been writing when it was read, and be done by now.
        String hashNow = hashOnDisk(file).orElse(hash);
        file.setCurrentHash(hashNow);
        if (!storedHash.equals(hashNow) && !isGrimmorys(file, hashNow)) {
            eventPublisher.publishEvent(new BookFileReplacedEvent(file.getId(), hashNow));
        }
    }

    private boolean isGrimmorys(BookFileEntity file, String hash) {
        return writing.containsKey(file.getId()) || written.getIfPresent(new Content(file.getId(), hash)) != null;
    }
}
