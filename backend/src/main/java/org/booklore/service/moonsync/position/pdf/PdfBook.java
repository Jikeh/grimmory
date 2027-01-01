package org.booklore.service.moonsync.position.pdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.grimmory.pdfium4j.PdfDocument;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The pages of a PDF, read when they are needed. */
public final class PdfBook implements AutoCloseable {

    private final PdfDocument characters;
    private final PDDocument content;
    private final Map<Integer, PdfPage> pages = new HashMap<>();

    private PdfBook(PdfDocument characters, PDDocument content) {
        this.characters = characters;
        this.content = content;
    }

    /** @throws RuntimeException when it can't be read */
    public static PdfBook open(Path pdf) {
        PdfDocument characters = PdfDocument.open(pdf);
        try {
            return new PdfBook(characters, Loader.loadPDF(pdf.toFile()));
        } catch (IOException e) {
            characters.close();
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            characters.close();
            throw e;
        }
    }

    public int pageCount() {
        return characters.pageCount();
    }

    /** @param page from 0; empty when the PDF has no such page */
    public Optional<PdfPage> page(int page) {
        return page < 0 || page >= pageCount() || page >= content.getNumberOfPages() ? Optional.empty() : Optional.of(pages.computeIfAbsent(page, this::read));
    }

    private PdfPage read(int page) {
        List<PdfCharacter> text;
        try (var opened = characters.page(page)) {
            text = opened.extractTextWithBounds().stream().map(each -> new PdfCharacter(each.charCode(), each.left(), each.bottom(), each.right(), each.top())).toList();
        }
        PDRectangle shown = content.getPage(page).getCropBox();
        return new PdfPage(PdfPageText.of(text, glyphs(page)), shown.getLowerLeftX(), shown.getUpperRightY());
    }

    /** Without them there are still the characters, whose places Moon+'s text gives. */
    private List<PdfLetter> glyphs(int page) {
        try {
            Glyphs glyphs = new Glyphs();
            glyphs.setStartPage(page + 1);
            glyphs.setEndPage(page + 1);
            glyphs.getText(content);
            return glyphs.found;
        } catch (IOException | RuntimeException _) {
            return List.of();
        }
    }

    private static final class Glyphs extends PDFTextStripper {

        private final List<PdfLetter> found = new ArrayList<>();

        private Glyphs() {
            setSuppressDuplicateOverlappingText(false);
        }

        @Override
        protected void processTextPosition(TextPosition glyph) {
            if (glyph.getUnicode() != null && !glyph.getUnicode().isEmpty()) {
                found.add(new PdfLetter(glyph.getUnicode(), glyph.getXDirAdj(), glyph.getWidthDirAdj(), glyph.getYDirAdj(), glyph.getFontSizeInPt()));
            }
        }
    }

    @Override
    public void close() {
        try {
            content.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            characters.close();
        }
    }
}
