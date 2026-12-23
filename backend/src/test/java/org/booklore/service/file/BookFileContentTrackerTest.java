package org.booklore.service.file;

import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.service.event.BookFileReplacedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class BookFileContentTrackerTest {

    @Mock
    private ApplicationEventPublisher eventPublisher;
    @InjectMocks
    private BookFileContentTracker tracker;

    @Test
    void aChangeFromOutsideIsAReplacement() {
        tracker.foundOnDisk(file(1, "old"), "new");

        verify(eventPublisher).publishEvent(new BookFileReplacedEvent(1L, "new"));
    }

    @Test
    void whatGrimmoryWroteIsNot() {
        tracker.writtenByGrimmory(file(1, "old"), "first");
        tracker.writtenByGrimmory(file(1, "old"), "second");

        tracker.foundOnDisk(file(1, "old"), "first");
        tracker.foundOnDisk(file(1, "old"), "second");

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void whatGrimmoryWroteToAnotherFileIs() {
        tracker.writtenByGrimmory(file(1, "old"), "new");

        tracker.foundOnDisk(file(2, "old"), "new");

        verify(eventPublisher).publishEvent(new BookFileReplacedEvent(2L, "new"));
    }

    @Test
    void theSameContentAndTheFirstHashAreNoReplacement() {
        tracker.foundOnDisk(file(1, "same"), "same");
        tracker.foundOnDisk(file(1, null), "first");

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void eitherWayTheHashIsStored() {
        BookFileEntity written = file(1, "old");
        BookFileEntity found = file(2, "old");

        tracker.writtenByGrimmory(written, "new");
        tracker.foundOnDisk(found, "new");

        assertThat(written.getCurrentHash()).isEqualTo("new");
        assertThat(found.getCurrentHash()).isEqualTo("new");
    }

    @Test
    void whatGrimmoryIsAboutToOverwriteIsLookedAtFirst(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("Dune.epub"), "someone else's");
        BookFileEntity file = file(1, "old", directory);

        tracker.aboutToWrite(file);
        tracker.aboutToWrite(file);

        verify(eventPublisher, times(1)).publishEvent(new BookFileReplacedEvent(1L, file.getCurrentHash()));
        assertThat(file.getCurrentHash()).isEqualTo(FileFingerprint.generateHash(directory.resolve("Dune.epub")));
    }

    @Test
    void aFileThatCannotBeReadIsNeitherReplacedNorAnError() {
        BookFileEntity file = file(1, "old");

        assertThat(BookFileContentTracker.hashOnDisk(file)).as("it has no path").isEmpty();
        tracker.write(file, () -> { });

        assertThat(file.getCurrentHash()).isEqualTo("old");
        verify(eventPublisher, never()).publishEvent(any());
    }

    /** A new cover and then the other metadata, for example. The watcher can come by in between, or finish only afterwards. */
    @Test
    void aFileGrimmoryWritesInSeveralStepsIsNotReplacedInBetween(@TempDir Path directory) throws IOException {
        Path path = directory.resolve("Dune.epub");
        Files.writeString(path, "as it was");
        String before = FileFingerprint.generateHash(path);
        AtomicReference<String> inBetween = new AtomicReference<>();
        BookFileEntity file = file(1, before, directory);

        tracker.write(file, () -> {
            writeTo(path, "with a new cover");
            inBetween.set(FileFingerprint.generateHash(path));
            tracker.foundOnDisk(file(1, before, directory), inBetween.get());
            writeTo(path, "with a new cover and title");
        });
        BookFileEntity asTheWatcherSeesIt = file(1, before, directory);
        tracker.foundOnDisk(asTheWatcherSeesIt, inBetween.get());

        verify(eventPublisher, never()).publishEvent(any());
        assertThat(asTheWatcherSeesIt.getCurrentHash()).isEqualTo(file.getCurrentHash()).isEqualTo(FileFingerprint.generateHash(path));

        Files.writeString(path, "someone else's");
        tracker.foundOnDisk(file, FileFingerprint.generateHash(path));
        verify(eventPublisher).publishEvent(any(BookFileReplacedEvent.class));
    }

    @Test
    void aWriteThatFailsHalfwayIsStillGrimmorys(@TempDir Path directory) throws IOException {
        Path path = directory.resolve("Dune.epub");
        Files.writeString(path, "as it was");
        String before = FileFingerprint.generateHash(path);

        assertThatThrownBy(() -> tracker.write(file(1, before, directory), () -> {
            writeTo(path, "with a new cover");
            throw new IllegalStateException("disk full");
        })).hasMessage("disk full");
        tracker.foundOnDisk(file(1, before, directory), FileFingerprint.generateHash(path));

        verify(eventPublisher, never()).publishEvent(any());
    }

    private static void writeTo(Path path, String content) {
        try {
            Files.writeString(path, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static BookFileEntity file(long id, String storedHash, Path directory) {
        BookFileEntity file = file(id, storedHash);
        file.setFileName("Dune.epub");
        file.setFileSubPath("");
        file.setBook(BookEntity.builder().libraryPath(LibraryPathEntity.builder().path(directory.toString()).build()).build());
        return file;
    }

    private static BookFileEntity file(long id, String storedHash) {
        return BookFileEntity.builder().id(id).currentHash(storedHash).build();
    }
}
