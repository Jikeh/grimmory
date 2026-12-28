package org.booklore.service.moonsync;

import org.booklore.service.moonsync.BookPlaces.InMoon;
import org.booklore.service.moonsync.BookPlaces.InReader;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.grimmory.pdfium4j.PdfDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every page of a PDF, both ways: what {@code RandomPlacesTest} is for books with text. With made-up PDFs, and those under the folder
 * {@code MOON_RANDOM_BOOKS}, if that is set: {@code just api test-moon-random}.
 */
class EveryPdfPageTest {

    @TempDir
    Path dir;

    @Test
    void isTheSamePageOnBothSides() throws IOException {
        List<String> wrong = new ArrayList<>();
        List<Path> pdfs = pdfs();
        int pages = 0;
        for (Path file : pdfs) {
            PdfPlaces pdf = PdfPlaces.read(file);
            int count = pagesIn(file);
            pages += count;
            for (int page = 1; page <= count; page++) {
                check(pdf, page, count).forEach(problem -> wrong.add(file.getFileName() + ": " + problem));
            }
            assertThat(pdf.toMoon(String.valueOf(count + 1), null)).as("after the last page of %s", file.getFileName()).isEmpty();
        }
        System.out.printf("%d PDFs, %d pages, %d wrong%n", pdfs.size(), pages, wrong.size());
        assertThat(wrong).isEmpty();
    }

    private static List<String> check(PdfPlaces pdf, int page, int count) {
        List<String> problems = new ArrayList<>();
        InMoon inMoon = pdf.toMoon(String.valueOf(page), null).orElseThrow();
        if (!inMoon.equals(new InMoon(String.valueOf(page - 1), true))) {
            problems.add("page " + page + " is " + inMoon + " in Moon+");
        }
        double percent = pdf.percentInMoon(new GrimmoryPlace(String.valueOf(page), 0f, null));
        // As it goes over Drive.
        MoonPosition written = MoonPosition.parse(MoonPlace.positionAt(inMoon.key(), "1", percent).serialize());
        if (!pdf.toReader(written).equals(Optional.of(new InReader(String.valueOf(page), null, true)))) {
            problems.add("page " + page + " comes back as " + pdf.toReader(written) + " from " + written.serialize());
        }
        if (written.percent() == 100 != (page == count)) {
            problems.add("page " + page + " of " + count + " is " + written.serialize());
        }
        return problems;
    }

    private static int pagesIn(Path pdf) {
        try (PdfDocument document = PdfDocument.open(pdf)) {
            return document.pageCount();
        }
    }

    private List<Path> pdfs() throws IOException {
        List<Path> pdfs = new ArrayList<>();
        for (int pages : new int[]{1, 2, 3, 7, MadeUpPdf.PAGES, 3000}) {
            pdfs.add(MadeUpPdf.write(dir.resolve("made-up-" + pages + ".pdf"), pages));
        }
        String folder = System.getenv("MOON_RANDOM_BOOKS");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.walk(Path.of(folder))) {
                files.filter(file -> file.toString().toLowerCase(Locale.ROOT).endsWith(".pdf")).sorted().forEach(pdfs::add);
            }
        }
        return pdfs;
    }
}
