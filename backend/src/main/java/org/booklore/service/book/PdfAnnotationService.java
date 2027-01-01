package org.booklore.service.book;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.booklore.repository.PdfAnnotationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.booklore.service.event.HighlightChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.booklore.model.entity.PdfAnnotationEntity;

@Service
@RequiredArgsConstructor
@Slf4j
public class PdfAnnotationService {

    private static final int MAX_ATTEMPTS = 3;

    private final PdfAnnotationRepository pdfAnnotationRepository;
    private final AuthenticationService authenticationService;
    private final PdfAnnotationPersistenceHandler pdfAnnotationPersistenceHandler;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional(readOnly = true)
    public Optional<String> getAnnotations(Long bookId) {
        Long userId = getCurrentUserId();
        return pdfAnnotationRepository.findByBookIdAndUserId(bookId, userId)
                .map(PdfAnnotationEntity::getData);
    }

    /** Replaces all annotations. Whatever was saved since the caller loaded them is lost, so {@link #changeAnnotations} is the one to use. */
    public void saveAnnotations(Long bookId, String data) {
        Long userId = getCurrentUserId();
        retrying(bookId, userId, () -> pdfAnnotationPersistenceHandler.saveOrUpdate(bookId, userId, data));
        eventPublisher.publishEvent(new HighlightChangedEvent(userId, bookId, false));
    }

    /**
     * A user's annotations in a book, each as the reader stores it: {@code {annotation: {id, type, …}, ctx}}.
     *
     * @return empty when they are in an older format, whose annotations can't be told apart
     */
    @Transactional(readOnly = true)
    public Optional<List<JsonNode>> annotationsOf(long userId, long bookId) {
        try {
            return Optional.of(StoredPdfAnnotations.parse(pdfAnnotationRepository.findByBookIdAndUserId(bookId, userId).map(PdfAnnotationEntity::getData).orElse(null), objectMapper).items());
        } catch (StoredPdfAnnotations.OldFormatException _) {
            return Optional.empty();
        }
    }

    /** @throws APIException a conflict when what is stored is in an older format, which only {@link #saveAnnotations} can replace */
    public void changeAnnotations(Long bookId, PdfAnnotationChanges changes) {
        Long userId = getCurrentUserId();
        changeAnnotations(userId, bookId, changes);
        eventPublisher.publishEvent(new HighlightChangedEvent(userId, bookId, changes.created().isEmpty() && changes.updated().isEmpty()));
    }

    /** {@link #changeAnnotations(Long, PdfAnnotationChanges)} by something else than that user: nobody is told that they did it. */
    public void changeAnnotations(Long userId, Long bookId, PdfAnnotationChanges changes) {
        try {
            retrying(bookId, userId, () -> pdfAnnotationPersistenceHandler.change(bookId, userId, changes));
        } catch (StoredPdfAnnotations.OldFormatException _) {
            throw ApiError.PDF_ANNOTATIONS_IN_OLD_FORMAT.createException();
        } catch (IllegalArgumentException e) {
            throw ApiError.GENERIC_BAD_REQUEST.createException(e.getMessage());
        }
    }

    /**
     * {@link #changeAnnotations(Long, Long, PdfAnnotationChanges)} by a sync, which takes a while to work out what is to be changed.
     *
     * @param seen the annotations that it went by, as {@link #annotationsOf} gave them
     * @return false when someone has changed one of them since, and nothing was done
     */
    public boolean changeIfAsSeen(long userId, long bookId, PdfAnnotationChanges changes, List<JsonNode> seen) {
        AtomicBoolean isDone = new AtomicBoolean();
        retrying(bookId, userId, () -> isDone.set(pdfAnnotationPersistenceHandler.changeIfAsSeen(bookId, userId, changes, seen)));
        return isDone.get();
    }

    /**
     * Saves again when someone else saved at the same time. {@link PdfAnnotationPersistenceHandler} does each attempt in a transaction of its own
     * (REQUIRES_NEW), so that a failed one doesn't poison that of the request.
     */
    private static void retrying(Long bookId, Long userId, Runnable save) {
        for (int attempt = 1; ; attempt++) {
            try {
                save.run();
                return;
            } catch (ObjectOptimisticLockingFailureException | DataIntegrityViolationException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    log.error("Failed to save PDF annotations for book {}/user {} after {} attempts: {}", bookId, userId, attempt, e.getMessage());
                    throw e;
                }
                log.info("Concurrent update for PDF annotations (book {}, user {}), attempt {}/{}. Reason: {}", bookId, userId, attempt, MAX_ATTEMPTS, e.getMessage());
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ie);
                }
            }
        }
    }

    @Transactional
    public void deleteAnnotations(Long bookId) {
        Long userId = getCurrentUserId();
        pdfAnnotationRepository.deleteByBookIdAndUserId(bookId, userId);
        log.info("Deleted PDF annotations for book {} by user {}", bookId, userId);
    }

    private Long getCurrentUserId() {
        return authenticationService.getAuthenticatedUser().getId();
    }
}
