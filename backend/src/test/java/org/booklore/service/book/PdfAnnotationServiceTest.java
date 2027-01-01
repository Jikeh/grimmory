package org.booklore.service.book;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.booklore.model.entity.PdfAnnotationEntity;
import org.booklore.repository.BookRepository;
import org.booklore.repository.PdfAnnotationRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.event.HighlightChangedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PdfAnnotationServiceTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final PdfAnnotationChanges CREATE_B = new PdfAnnotationChanges(List.of(MAPPER.readTree("{\"annotation\":{\"id\":\"b\"}}")), null, null);

    @Mock
    private PdfAnnotationRepository repository;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private AuthenticationService authenticationService;
    @Mock
    private ApplicationEventPublisher events;
    private PdfAnnotationService service;

    @BeforeEach
    void setUp() {
        when(authenticationService.getAuthenticatedUser()).thenReturn(BookLoreUser.builder().id(7L).build());
        service = new PdfAnnotationService(repository, authenticationService, new PdfAnnotationPersistenceHandler(repository, bookRepository, userRepository, MAPPER), MAPPER, events);
    }

    @Test
    void whatASyncWroteMeanwhileStaysWhenTheReaderSaves() {
        PdfAnnotationEntity before = stored("a");
        PdfAnnotationEntity afterTheSync = stored("a", "synced");
        when(repository.findByBookIdAndUserId(3L, 7L)).thenReturn(Optional.of(before), Optional.of(before), Optional.of(afterTheSync));
        when(repository.saveAndFlush(any())).thenThrow(new ObjectOptimisticLockingFailureException(PdfAnnotationEntity.class, 1L)).thenAnswer(call -> call.getArgument(0));

        service.changeAnnotations(3L, CREATE_B);

        assertThat(afterTheSync.getData()).isEqualTo(stored("a", "synced", "b").getData());
    }

    /** As the reader does once for those of the former reader, which are only synced from then on. */
    @Test
    void savingAllOfThemIsAChangeToBeSyncedToo() {
        when(repository.findByBookIdAndUserId(3L, 7L)).thenReturn(Optional.of(stored("a")));

        service.saveAnnotations(3L, stored("a", "b").getData());

        verify(events).publishEvent(new HighlightChangedEvent(7L, 3L, false));
    }

    @Test
    void itGivesUpAfterThreeAttempts() {
        when(repository.findByBookIdAndUserId(3L, 7L)).thenAnswer(_ -> Optional.of(stored("a")));
        when(repository.saveAndFlush(any())).thenThrow(new ObjectOptimisticLockingFailureException(PdfAnnotationEntity.class, 1L));

        assertThatThrownBy(() -> service.changeAnnotations(3L, CREATE_B)).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        verify(repository, times(3)).saveAndFlush(any());
    }

    @Test
    void annotationsInTheOldFormatAreAConflictAndStayAsTheyAre() {
        when(repository.findByBookIdAndUserId(3L, 7L)).thenReturn(Optional.of(PdfAnnotationEntity.builder().data("[{\"annotationType\":9}]").build()));

        assertThatThrownBy(() -> service.changeAnnotations(3L, CREATE_B)).isInstanceOfSatisfying(APIException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));

        verify(repository, never()).saveAndFlush(any());
    }

    private static PdfAnnotationEntity stored(String... ids) {
        StoredPdfAnnotations annotations = StoredPdfAnnotations.parse(null, MAPPER);
        annotations.apply(new PdfAnnotationChanges(List.of(ids).stream().map(id -> MAPPER.readTree("{\"annotation\":{\"id\":\"%s\"}}".formatted(id))).toList(), null, null));
        return PdfAnnotationEntity.builder().data(annotations.toJson()).build();
    }
}
