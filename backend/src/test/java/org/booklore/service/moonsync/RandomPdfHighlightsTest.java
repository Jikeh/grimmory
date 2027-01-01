package org.booklore.service.moonsync;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.booklore.service.moonsync.position.epub.CampaignSettings;
import org.booklore.service.moonsync.position.pdf.PdfBook;
import org.booklore.service.moonsync.position.pdf.PdfCharacter;
import org.booklore.service.moonsync.position.pdf.PdfCopy;
import org.booklore.service.moonsync.position.pdf.PdfMarkup;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText;
import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;
import org.booklore.service.moonsync.position.pdf.PdfRect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Random highlights all over PDFs: one made on the phone is to cover the same words in Grimmory's reader, and the other way round, as far as Moon+'s numbers for them are certain. And all of them in the
 * copy that the phone downloads. Of a made-up PDF and those under the folder {@code MOON_RANDOM_BOOKS}, with {@code just api test-moon-random}.
 */
class RandomPdfHighlightsTest {

    private static final int LONGEST = 300;
    /** Times as many, as some pages have no text, or start or end with a blank. */
    private static final int TRIES = 20;

    @TempDir
    private Path dir;

    @Test
    void coverTheSameWordsOnBothSides() throws IOException {
        List<Path> pdfs = new ArrayList<>(List.of(MadeUpPdf.write(dir.resolve("made-up.pdf"), MadeUpPdf.PAGES)));
        pdfs.addAll(CampaignSettings.books("pdf"));
        int places = CampaignSettings.number("MOON_RANDOM_PLACES", 50);
        Random random = new Random(CampaignSettings.number("MOON_RANDOM_SEED", 1));
        List<String> report = new ArrayList<>();
        List<String> wrong = new ArrayList<>();
        for (Path pdf : pdfs) {
            try (PdfBook book = PdfBook.open(pdf)) {
                report.add(check(pdf, book, places, random, wrong));
            } catch (RuntimeException e) {
                report.add(pdf.getFileName() + ": can't be read, " + e);
            }
        }
        report.addAll(wrong);
        Files.writeString(CampaignSettings.out().resolve("pdf-highlights.txt"), String.join("\n", report) + "\n");
        assertThat(wrong).isEmpty();
    }

    private String check(Path pdf, PdfBook book, int places, Random random, List<String> wrong) throws IOException {
        List<PdfMarkup> markups = new ArrayList<>();
        int uncertain = 0;
        int notOnePassage = 0;
        int withOneMore = 0;
        for (int attempt = 0; attempt < places * TRIES && markups.size() < places; attempt++) {
            int number = random.nextInt(book.pageCount());
            PdfPage page = book.page(number).orElseThrow();
            Optional<Range> picked = pick(page.text(), random);
            if (picked.isEmpty()) {
                continue;
            }
            Range range = picked.get();
            String words = page.text().text(range);
            List<PdfRect> boxes = page.boxes(range);
            markups.add(new PdfMarkup(number, boxes, PdfMarkup.Style.HIGHLIGHT, String.valueOf(words.hashCode()), 0xFFFF00, 0.4, "", null));
            // Of letters that are one sign on the page, all are covered. As the reader's highlight is looked up to be sent, and Moon+'s to be shown.
            Optional<Range> covered = page.passage(boxes);
            if (covered.isEmpty()) {
                notOnePassage++;
            } else if (isOneSignMore(covered.get(), range)) {
                withOneMore++;
            } else if (!boxes.equals(page.boxes(covered.get()))) {
                wrong.add("%s, page %d: the boxes of \"%s\" cover \"%s\"".formatted(pdf.getFileName(), number + 1, words, page.text().text(covered.get())));
            }
            Optional<Range> inMoon = page.text().inMoon(range);
            if (inMoon.isEmpty()) {
                uncertain++;
            } else if (!page.text().find(words, inMoon.get().first()).equals(Optional.of(range))) {
                wrong.add("%s, page %d: \"%s\" at Moon+'s %d is found elsewhere".formatted(pdf.getFileName(), number + 1, words, inMoon.get().first()));
            }
        }
        Path copy = dir.resolve("copy.pdf");
        long started = System.nanoTime();
        PdfCopy.write(pdf, copy, markups);
        long took = (System.nanoTime() - started) / 1_000_000;
        try (PDDocument written = Loader.loadPDF(copy.toFile()); PDDocument before = Loader.loadPDF(pdf.toFile())) {
            int added = 0;
            for (int number = 0; number < before.getNumberOfPages(); number++) {
                added += written.getPage(number).getAnnotations().size() - before.getPage(number).getAnnotations().size();
            }
            if (added != markups.size()) {
                wrong.add("%s: %d of %d highlights are in the copy".formatted(pdf.getFileName(), added, markups.size()));
            }
        }
        return "%s: %d highlights, %d whose numbers in Moon+ aren't certain, %d that aren't one passage by their boxes, %d with a letter more; the copy took %d ms and has %d bytes more".formatted(
                pdf.getFileName(), markups.size(), uncertain, notOnePassage, withOneMore, took, Files.size(copy) - Files.size(pdf));
    }

    /** As one that stands in the box of a line next to it, or is drawn as one sign with it. */
    private static boolean isOneSignMore(Range covered, Range range) {
        int more = range.first() - covered.first() + covered.last() - range.last();
        return covered.first() <= range.first() && covered.last() >= range.last() && more > 0 && more <= 3;
    }

    /** From a letter to a letter. */
    private static Optional<Range> pick(PdfPageText text, Random random) {
        List<PdfCharacter> all = text.characters();
        if (all.isEmpty()) {
            return Optional.empty();
        }
        int first = random.nextInt(all.size());
        int last = Math.min(all.size() - 1, first + random.nextInt(LONGEST));
        return hasBox(all.get(first)) && hasBox(all.get(last)) ? Optional.of(new Range(first, last)) : Optional.empty();
    }

    private static boolean hasBox(PdfCharacter character) {
        return Character.isLetterOrDigit(character.code()) && character.right() > character.left() && character.top() > character.bottom();
    }
}
