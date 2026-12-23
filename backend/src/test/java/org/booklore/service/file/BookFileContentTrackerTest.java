package org.booklore.service.file;

import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.service.event.BookFileReplacedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class BookFileContentTrackerTest {

    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final BookFileContentTracker tracker = new BookFileContentTracker(eventPublisher);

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
        BookFileEntity file = file(1, "old");
        file.setFileName("Dune.epub");
        file.setFileSubPath("");
        file.setBook(BookEntity.builder().libraryPath(LibraryPathEntity.builder().path(directory.toString()).build()).build());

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

    private static BookFileEntity file(long id, String storedHash) {
        return BookFileEntity.builder().id(id).currentHash(storedHash).build();
    }
}
