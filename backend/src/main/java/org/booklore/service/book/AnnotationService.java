package org.booklore.service.book;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.exception.ApiError;
import org.booklore.mapper.AnnotationMapper;
import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.repository.AnnotationRepository;
import org.booklore.repository.BookRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.event.HighlightChangedEvent;
import org.booklore.service.event.HighlightDeletedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class AnnotationService {

    private final AnnotationRepository annotationRepository;
    private final BookRepository bookRepository;
    private final UserRepository userRepository;
    private final AuthenticationService authenticationService;
    private final AnnotationMapper mapper;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional(readOnly = true)
    public List<Annotation> getAnnotationsForBook(Long bookId) {
        return getAnnotationsForBook(getCurrentUserId(), bookId);
    }

    /** As {@link #getAnnotationsForBook(Long)}, of any user, whoever is logged in. The same goes for all that take one. */
    @Transactional(readOnly = true)
    public List<Annotation> getAnnotationsForBook(Long userId, Long bookId) {
        return annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(bookId, userId)
                .stream()
                .map(mapper::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public Annotation getAnnotationById(Long annotationId) {
        return mapper.toDto(findAnnotationByIdAndUser(annotationId, getCurrentUserId()));
    }

    @Transactional
    public Annotation createAnnotation(CreateAnnotationRequest request) {
        Long userId = getCurrentUserId();
        Annotation created = createAnnotation(userId, request);
        eventPublisher.publishEvent(new HighlightChangedEvent(userId, created.getBookId(), false));
        return created;
    }

    @Transactional
    public Annotation createAnnotation(Long userId, CreateAnnotationRequest request) {
        validateNoDuplicateAnnotation(request.getCfi(), request.getBookId(), userId);

        String color = request.getColor() != null ? request.getColor() : "#FFFF00";
        String style = request.getStyle() != null ? request.getStyle() : "highlight";

        AnnotationEntity annotation = AnnotationEntity.builder()
                .cfi(request.getCfi())
                .text(request.getText())
                .color(color)
                .style(style)
                .note(request.getNote())
                .chapterTitle(request.getChapterTitle())
                .book(findBook(request.getBookId()))
                .user(findUser(userId))
                .build();

        log.info("Creating annotation for book {} by user {}", request.getBookId(), userId);
        return mapper.toDto(annotationRepository.save(annotation));
    }

    @Transactional
    public Annotation updateAnnotation(Long annotationId, UpdateAnnotationRequest request) {
        Long userId = getCurrentUserId();
        Annotation updated = updateAnnotation(userId, annotationId, request);
        eventPublisher.publishEvent(new HighlightChangedEvent(userId, updated.getBookId(), false));
        return updated;
    }

    @Transactional
    public Annotation updateAnnotation(Long userId, Long annotationId, UpdateAnnotationRequest request) {
        AnnotationEntity annotation = findAnnotationByIdAndUser(annotationId, userId);

        applyUpdates(annotation, request);

        log.info("Updating annotation {}", annotationId);
        return mapper.toDto(annotationRepository.save(annotation));
    }

    @Transactional
    public void deleteAnnotation(Long annotationId) {
        Long userId = getCurrentUserId();
        Annotation deleted = mapper.toDto(findAnnotationByIdAndUser(annotationId, userId));
        eventPublisher.publishEvent(new HighlightDeletedEvent(deleted));
        deleteAnnotation(userId, annotationId);
        eventPublisher.publishEvent(new HighlightChangedEvent(userId, deleted.getBookId(), true));
    }

    @Transactional
    public void deleteAnnotation(Long userId, Long annotationId) {
        AnnotationEntity annotation = findAnnotationByIdAndUser(annotationId, userId);
        log.info("Deleting annotation {}", annotationId);
        annotationRepository.delete(annotation);
    }

    private Long getCurrentUserId() {
        return authenticationService.getAuthenticatedUser().getId();
    }

    private AnnotationEntity findAnnotationByIdAndUser(Long annotationId, Long userId) {
        return annotationRepository.findByIdAndUserId(annotationId, userId)
                .orElseThrow(() -> ApiError.RESOURCE_NOT_FOUND.createException("Annotation", annotationId));
    }

    private BookEntity findBook(Long bookId) {
        return bookRepository.findById(bookId)
                .orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(bookId));
    }

    private BookLoreUserEntity findUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));
    }

    private void validateNoDuplicateAnnotation(String cfi, Long bookId, Long userId) {
        boolean exists = annotationRepository.existsByCfiAndBookIdAndUserId(cfi, bookId, userId);
        if (exists) {
            throw new APIException("Annotation already exists at this location", HttpStatus.CONFLICT);
        }
    }

    private void applyUpdates(AnnotationEntity annotation, UpdateAnnotationRequest request) {
        Optional.ofNullable(request.getColor()).ifPresent(annotation::setColor);
        Optional.ofNullable(request.getStyle()).ifPresent(annotation::setStyle);
        Optional.ofNullable(request.getNote()).ifPresent(annotation::setNote);
    }
}
