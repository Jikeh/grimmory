package org.booklore.service.moonsync.position.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PdfBookTest {

    @TempDir
    private Path folder;

    @Test
    void aPassageHasABoxForEachLineAndIsFoundByThem() throws IOException {
        try (PdfBook book = PdfBook.open(pdf(null, 0))) {
            PdfPage page = book.page(0).orElseThrow();
            Range range = page.text().find("second line\r\nand a third", 0).orElseThrow();

            List<PdfRect> boxes = page.boxes(range);

            assertThat(boxes).hasSize(2);
            // 20 points from the left, and the second line's letters stand 130 points below the page's upper edge.
            assertThat(boxes.getLast().x()).isCloseTo(20, within(1.0));
            assertThat(boxes.getFirst().y() + boxes.getFirst().height()).isCloseTo(130, within(3.0));
            assertThat(page.passage(boxes)).contains(range);
        }
    }

    @Test
    void boxesStartAtTheCornerOfWhatIsShown() throws IOException {
        try (PdfBook whole = PdfBook.open(pdf(null, 0)); PdfBook cropped = PdfBook.open(pdf(new PDRectangle(10, 30, 250, 350), 90))) {
            PdfRect before = firstBox(whole);
            PdfRect after = firstBox(cropped);

            assertThat(after.x()).isCloseTo(before.x() - 10, within(0.01));
            assertThat(after.y()).isCloseTo(before.y() - 20, within(0.01));
        }
    }

    @Test
    void moonCountsTheBlanksThatPdfiumLeavesOut() throws IOException {
        try (PdfBook book = PdfBook.open(pdf(null, 0))) {
            PdfPageText text = book.page(0).orElseThrow().text();

            assertThat(text.inMoon(text.find("first", 0).orElseThrow())).contains(new Range(7, 11));
        }
    }

    @Test
    void thereIsNoPageBehindTheLastOne() throws IOException {
        try (PdfBook book = PdfBook.open(pdf(null, 0))) {
            assertThat(book.pageCount()).isEqualTo(1);
            assertThat(book.page(1)).isEmpty();
            assertThat(book.page(-1)).isEmpty();
        }
    }

    private static PdfRect firstBox(PdfBook book) {
        PdfPage page = book.page(0).orElseThrow();
        return page.boxes(page.text().find("first", 0).orElseThrow()).getFirst();
    }

    /** 300 by 400 points, with three lines, each 30 below the other. */
    private Path pdf(PDRectangle shown, int turned) throws IOException {
        Path file = folder.resolve("book-" + turned + ".pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(300, 400));
            if (shown != null) {
                page.setCropBox(shown);
            }
            page.setRotation(turned);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                int y = 300;
                for (String line : List.of("The    first line", "the second line", "and a third one")) {
                    content.beginText();
                    content.newLineAtOffset(20, y);
                    content.showText(line);
                    content.endText();
                    y -= 30;
                }
            }
            document.save(file.toFile());
        }
        return file;
    }
}
