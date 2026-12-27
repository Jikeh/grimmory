package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.repository.UserBookFileProgressRepository;
import org.booklore.repository.UserBookProgressRepository;
import org.booklore.service.event.BookReadEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Where the linked user is in a book file. */
@Component
@RequiredArgsConstructor
class GrimmoryPlaces {

    private final UserBookFileProgressRepository progressRepository;
    private final UserBookProgressRepository bookProgressRepository;

    @Transactional(readOnly = true)
    public GrimmoryPlace in(MoonLinkedFile link) {
        return progressRepository.findByUserIdAndBookFileId(link.userId(), link.bookFileId()).map(GrimmoryPlace::of)
                .or(() -> fromBeforeFiles(link).map(progress -> GrimmoryPlace.of(BookReadEvent.Place.shared(progress, link.type()), progress.getLastReadTime())))
                .orElse(GrimmoryPlace.NONE);
    }

    /** Before V100 progress was kept per book, for its primary file. It is still what the book's page shows. */
    @Transactional(readOnly = true)
    public Optional<UserBookProgressEntity> fromBeforeFiles(MoonLinkedFile link) {
        return bookProgressRepository.findByUserIdAndBookId(link.userId(), link.bookId())
                .filter(_ -> progressRepository.findByUserIdAndBookFileBookId(link.userId(), link.bookId()).isEmpty())
                .filter(progress -> Optional.ofNullable(progress.getBook().getPrimaryBookFile()).map(BookFileEntity::getId)
                        .filter(id -> id == link.bookFileId()).isPresent());
    }
}
