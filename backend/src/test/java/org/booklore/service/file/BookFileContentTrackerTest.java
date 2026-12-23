package org.booklore.service.file;

import org.booklore.model.entity.BookFileEntity;
import org.booklore.service.event.BookFileReplacedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BookFileContentTrackerTest {

    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final BookFileContentTracker tracker = new BookFileContentTracker(eventPublisher);

    @Test
    void aChangeFromOutsideIsAReplacement() {
        tracker.foundOnDisk(file(1, "old"), "new");

        verify(eventPublisher).publishEvent(new BookFileReplacedEvent(1L));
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

        verify(eventPublisher).publishEvent(new BookFileReplacedEvent(2L));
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

    private static BookFileEntity file(long id, String storedHash) {
        return BookFileEntity.builder().id(id).currentHash(storedHash).build();
    }
}
