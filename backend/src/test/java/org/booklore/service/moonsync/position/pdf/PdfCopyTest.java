package org.booklore.service.moonsync.position.pdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.booklore.service.moonsync.position.pdf.PdfMarkup.Style;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfCopyTest {

    private static final Instant AT = Instant.parse("2027-01-01T12:00:00Z");

    @TempDir
    private Path folder;

    @ParameterizedTest
    @EnumSource(Style.class)
    void aHighlightIsInTheCopyAndDrawn(Style style) throws IOException {
        Path copy = copyOf(pdf(_ -> {
        }), markup(0, style, "A note\nin two lines", new PdfRect(20, 30, 100, 12), new PdfRect(20, 50, 60, 12)));

        try (PDDocument written = Loader.loadPDF(copy.toFile())) {
            assertThat(written.getPage(1).getAnnotations()).isEmpty();
            PDAnnotationTextMarkup one = (PDAnnotationTextMarkup) written.getPage(0).getAnnotations().getFirst();
            assertThat(one.getContents()).isEqualTo("A note\nin two lines");
            assertThat(one.getAnnotationName()).isEqualTo("12345");
            assertThat(one.getConstantOpacity()).isEqualTo(0.5f);
            assertThat(one.getModifiedDate()).contains("20270101120000");
            // From the lower left corner of a page that is 300 high.
            assertThat(one.getQuadPoints()).containsExactly(20, 270, 120, 270, 20, 258, 120, 258, 20, 250, 80, 250, 20, 238, 80, 238);
            assertThat(reds(written)).isPositive();
        }
    }

    @Test
    void placesCountFromWhatIsShownOfThePage() throws IOException {
        Path copy = copyOf(pdf(document -> document.getPage(0).setCropBox(new PDRectangle(10, 20, 200, 250))), markup(0, Style.HIGHLIGHT, "", new PdfRect(5, 6, 100, 12)));

        try (PDDocument written = Loader.loadPDF(copy.toFile())) {
            PDAnnotationTextMarkup one = (PDAnnotationTextMarkup) written.getPage(0).getAnnotations().getFirst();
            assertThat(Arrays.copyOf(one.getQuadPoints(), 2)).containsExactly(15, 264);
            assertThat(one.getContents()).isNull();
        }
    }

    /** The list of annotations can be the page's own, or an object apart. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whatIsInThePdfStays(boolean isApart) throws IOException {
        Path pdf = pdf(document -> {
            PDAnnotation own = new PDAnnotationText();
            own.setContents("The publisher's");
            document.getPage(0).setAnnotations(List.of(own));
            if (isApart) {
                var page = document.getPage(0).getCOSObject();
                page.setItem(COSName.ANNOTS, new COSObject(page.getCOSArray(COSName.ANNOTS)));
            }
        });
        byte[] before = Files.readAllBytes(pdf);

        Path copy = copyOf(pdf, markup(0, Style.HIGHLIGHT, "Mine", new PdfRect(20, 30, 100, 12)), markup(0, Style.UNDERLINE, "Too", new PdfRect(20, 80, 100, 12)));

        try (PDDocument written = Loader.loadPDF(copy.toFile())) {
            assertThat(written.getPage(0).getAnnotations()).extracting(PDAnnotation::getContents).containsExactly("The publisher's", "Mine", "Too");
        }
        assertThat(pdf).hasBinaryContent(before);
        assertThat(Arrays.copyOf(Files.readAllBytes(copy), before.length)).as("only added to").isEqualTo(before);
    }

    @Test
    void aPdfThatAnyoneMayReadButNotPrintGetsThemToo() throws IOException {
        Path pdf = pdf(document -> {
            AccessPermission permission = new AccessPermission();
            permission.setCanPrint(false);
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "", permission);
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
        });

        Path copy = copyOf(pdf, markup(0, Style.HIGHLIGHT, "A note", new PdfRect(20, 30, 100, 12)));

        try (PDDocument written = Loader.loadPDF(copy.toFile())) {
            assertThat(written.getPage(0).getAnnotations()).extracting(PDAnnotation::getContents).containsExactly("A note");
            assertThat(reds(written)).isPositive();
        }
    }

    @Test
    void aPageThatIsNotThereIsPassedOver() throws IOException {
        Path copy = copyOf(pdf(_ -> {
        }), markup(7, Style.HIGHLIGHT, "", new PdfRect(20, 30, 100, 12)));

        try (PDDocument written = Loader.loadPDF(copy.toFile())) {
            assertThat(written.getPage(0).getAnnotations()).isEmpty();
        }
    }

    @Test
    void somethingElseThanAPdfIsRefused() throws IOException {
        Path other = Files.writeString(folder.resolve("other.pdf"), "No PDF at all");

        assertThatThrownBy(() -> copyOf(other)).isInstanceOfAny(IOException.class, RuntimeException.class);
    }

    private Path copyOf(Path pdf, PdfMarkup... highlights) throws IOException {
        Path copy = folder.resolve("copy.pdf");
        PdfCopy.write(pdf, copy, List.of(highlights));
        return copy;
    }

    private static PdfMarkup markup(int page, Style style, String note, PdfRect... boxes) {
        return new PdfMarkup(page, List.of(boxes), style, "12345", 0xFF0000, 0.5, note, AT);
    }

    /** How much of the first page is reddish. */
    private static long reds(PDDocument document) throws IOException {
        BufferedImage drawn = new PDFRenderer(document).renderImage(0, 3);
        return Arrays.stream(drawn.getRGB(0, 0, drawn.getWidth(), drawn.getHeight(), null, 0, drawn.getWidth()))
                .filter(each -> (each >> 16 & 0xFF) > 200 && (each & 0xFF) < 200).count();
    }

    private interface Change {
        void to(PDDocument document) throws IOException;
    }

    private Path pdf(Change change) throws IOException {
        Path pdf = folder.resolve("book.pdf");
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage(new PDRectangle(300, 300)));
            document.addPage(new PDPage(new PDRectangle(300, 300)));
            change.to(document);
            document.save(pdf.toFile());
        }
        return pdf;
    }
}
