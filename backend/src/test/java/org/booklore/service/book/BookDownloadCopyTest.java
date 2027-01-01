package org.booklore.service.book;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A file that was made for one download. */
class BookDownloadCopyTest {

    private final BookDownloadService service = new BookDownloadService(null, null);
    private final AtomicInteger sent = new AtomicInteger();
    @TempDir
    private Path folder;

    @Test
    void isSentUnderTheBooksNameAndDeletedThen() throws IOException {
        Path copy = Files.writeString(folder.resolve("moon-123.pdf"), "content");
        ResponseEntity<StreamingResponseBody> download = service.downloadCopy(copy, "Book.pdf", sent::incrementAndGet);

        assertThat(download.getHeaders().getContentLength()).isEqualTo(7);
        assertThat(download.getHeaders().getContentDisposition().getFilename()).isEqualTo("Book.pdf");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        download.getBody().writeTo(out);

        assertThat(out).hasToString("content");
        assertThat(sent).hasValue(1);
        assertThat(copy).doesNotExist();
    }

    @Test
    void isDeletedButNotSentWhenTheAppHangsUp() throws IOException {
        Path copy = Files.writeString(folder.resolve("moon-123.pdf"), "content");
        StreamingResponseBody body = service.downloadCopy(copy, "Book.pdf", sent::incrementAndGet).getBody();

        assertThatThrownBy(() -> body.writeTo(new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("Broken pipe");
            }
        })).isInstanceOf(IOException.class);

        assertThat(sent).hasValue(0);
        assertThat(copy).doesNotExist();
    }
}
