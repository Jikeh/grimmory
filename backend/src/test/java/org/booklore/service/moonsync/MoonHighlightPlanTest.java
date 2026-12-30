package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/** What {@link MoonHighlightDatabaseTest} can't have, as its book hides no text. */
class MoonHighlightPlanTest {

    @TempDir
    Path dir;

    /**
     * The reader has the stars in what someone selects, and Moon+ hasn't. When nothing is known of the highlight any more, as after the book was linked anew, it is
     * still the same. The one in Grimmory goes on to the blank after it, so its CFI is another one.
     */
    @Test
    void aHighlightOverHiddenTextIsPairedWithMoons() throws IOException {
        MoonCfiConverter book = book("<p>One two.</p><p style=\"display:none\">* * *</p><p>Three four.</p>");
        Annotation here = Annotation.builder().id(7L).cfi("epubcfi(/6/2!/4,/2/1:4,/6/1:6)").text("two.* * *Three ").color("#00AAFF")
                .updatedAt(LocalDateTime.of(2020, 1, 1, 0, 0)).build();
        MoonAnnotationRecord there = new MoonAnnotationRecord("1", "Book", "/a.epub", "/a.epub", 0, 0, 4, 10, 1996532479, 1700000000000L, "", "", "", "0", "0", "0")
                .withHighlightedText("two.\nThree");

        MoonHighlightPlan plan = MoonHighlightPlan.of(1, List.of(there), List.of(), List.of(), List.of(here), () -> book,
                new MoonHighlightPlan.Source(true, false, true, MoonHighlightPlan.Source.Writer.MOON, Instant.now(), null));

        assertThat(plan.steps()).singleElement().satisfies(step -> {
            assertThat(step.annotation()).isEqualTo(7L);
            assertThat(step.toMake()).isNull();
        });
    }

    private MoonCfiConverter book(String body) throws IOException {
        Path file = dir.resolve("book.epub");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, String> entry : Map.of(
                    "META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"a.opf\"/></rootfiles></container>",
                    "a.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\"><metadata/><manifest><item id=\"a\" href=\"a.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>"
                            + "<spine><itemref idref=\"a\"/></spine></package>",
                    "a.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>" + body + "</body></html>").entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(UTF_8));
            }
        }
        return new MoonCfiConverter(SyncedBooks.read(file), MoonRenderMode.DEFAULT);
    }
}
