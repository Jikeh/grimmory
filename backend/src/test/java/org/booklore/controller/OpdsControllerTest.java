package org.booklore.controller;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.config.security.userdetails.OpdsUserDetails;
import org.booklore.exception.APIException;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.OpdsUserV2;
import org.booklore.service.book.BookDownloadService;
import org.booklore.service.book.BookService;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.moonsync.MoonSyncService;
import org.booklore.service.moonsync.PdfForPhone;
import org.booklore.service.opds.OpdsBookService;
import org.booklore.service.opds.OpdsFeedService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Who is told that a file was downloaded from the catalog. */
@ExtendWith(MockitoExtension.class)
class OpdsControllerTest {

    @Mock private OpdsFeedService opdsFeedService;
    @Mock private BookService bookService;
    @Mock private BookDownloadService bookDownloadService;
    @Mock private OpdsBookService opdsBookService;
    @Mock private AuthenticationService authenticationService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private MoonSyncService moonSyncService;
    @InjectMocks private OpdsController controller;

    @BeforeEach
    void signIn() {
        when(authenticationService.getOpdsUser()).thenReturn(new OpdsUserDetails(null, OpdsUserV2.builder().userId(7L).username("reader").build()));
    }

    @Test
    void saysWhichFileWasDownloadedByWhomAndWithWhat() {
        ResponseEntity<StreamingResponseBody> file = ResponseEntity.ok().build();
        when(bookDownloadService.downloadBookFile(3L, 30L)).thenReturn(file);

        assertThat(controller.downloadBook(3L, 30L, "Moon+ Reader")).isSameAs(file);

        verify(eventPublisher).publishEvent(new OpdsDownloadEvent(7, 30, "Moon+ Reader"));
    }

    @Test
    void moonGetsThePdfThatWasMadeForIt() {
        PdfForPhone made = new PdfForPhone(Path.of("made.pdf"), "Book.pdf", () -> {
        });
        ResponseEntity<StreamingResponseBody> file = ResponseEntity.ok().build();
        when(moonSyncService.pdfForPhone(7, 3, 30, "Moon+ Reader")).thenReturn(Optional.of(made));
        when(bookDownloadService.downloadCopy(made.file(), "Book.pdf", made.arrived())).thenReturn(file);

        assertThat(controller.downloadBook(3L, 30L, "Moon+ Reader")).isSameAs(file);

        verify(eventPublisher).publishEvent(new OpdsDownloadEvent(7, 30, "Moon+ Reader"));
    }

    @Test
    void saysNothingAboutADownloadThatFailed() {
        when(bookDownloadService.downloadBookFile(3L, 30L)).thenThrow(ApiError.FILE_NOT_FOUND.createException(30L));

        assertThatThrownBy(() -> controller.downloadBook(3L, 30L, "Moon+ Reader")).isInstanceOf(APIException.class);

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }
}
