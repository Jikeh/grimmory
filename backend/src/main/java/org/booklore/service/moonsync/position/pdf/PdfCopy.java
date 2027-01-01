package org.booklore.service.moonsync.position.pdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationHighlight;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquiggly;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationStrikeout;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationUnderline;
import org.grimmory.pdfium4j.PdfDocument;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.GregorianCalendar;
import java.util.List;

/** A copy of a PDF with highlights in it, which any reader shows. What the PDF has is copied as it is, and the highlights are added behind that. */
public final class PdfCopy {

    private PdfCopy() {
    }

    /**
     * @param pdf  isn't changed
     * @param copy is written over
     * @throws IOException      when the PDF can't be read or the copy can't be written
     * @throws RuntimeException when the PDF is broken, or the copy would be
     */
    public static void write(Path pdf, Path copy, List<PdfMarkup> highlights) throws IOException {
        int pages;
        try (PDDocument document = Loader.loadPDF(pdf.toFile()); OutputStream out = new BufferedOutputStream(Files.newOutputStream(copy))) {
            pages = document.getNumberOfPages();
            for (PdfMarkup highlight : highlights) {
                if (highlight.page() >= 0 && highlight.page() < pages) {
                    add(document, highlight);
                }
            }
            document.saveIncremental(out);
        }
        try (PdfDocument written = PdfDocument.open(copy)) {
            if (written.pageCount() != pages) {
                throw new IllegalStateException("The copy has " + written.pageCount() + " pages and not " + pages);
            }
        }
    }

    private static void add(PDDocument document, PdfMarkup highlight) throws IOException {
        PDPage page = document.getPage(highlight.page());
        PDRectangle shown = page.getCropBox();
        PDAnnotationTextMarkup annotation = switch (highlight.style()) {
            case HIGHLIGHT -> new PDAnnotationHighlight();
            case UNDERLINE -> new PDAnnotationUnderline();
            case SQUIGGLY -> new PDAnnotationSquiggly();
            case STRIKETHROUGH -> new PDAnnotationStrikeout();
        };
        PdfRect around = highlight.boxes().stream().reduce(PdfRect::with).orElseThrow();
        annotation.setRectangle(new PDRectangle((float) (shown.getLowerLeftX() + around.x()), (float) (shown.getUpperRightY() - around.y() - around.height()),
                (float) around.width(), (float) around.height()));
        annotation.setQuadPoints(quads(highlight.boxes(), shown));
        annotation.setAnnotationName(highlight.name());
        annotation.setPage(page);
        annotation.setPrinted(true);
        annotation.setColor(new PDColor(new float[]{(highlight.color() >> 16 & 0xFF) / 255f, (highlight.color() >> 8 & 0xFF) / 255f, (highlight.color() & 0xFF) / 255f}, PDDeviceRGB.INSTANCE));
        annotation.setConstantOpacity((float) highlight.opacity());
        if (!highlight.note().isEmpty()) {
            annotation.setContents(highlight.note());
        }
        if (highlight.changedAt() != null) {
            annotation.setModifiedDate(GregorianCalendar.from(highlight.changedAt().atZone(ZoneOffset.UTC)));
        }
        annotation.constructAppearances(document);
        List<PDAnnotation> annotations = new ArrayList<>(page.getAnnotations());
        annotations.add(annotation);
        page.setAnnotations(annotations);
        page.getCOSObject().getCOSArray(COSName.ANNOTS).setNeedToBeUpdated(true);
        page.getCOSObject().setNeedToBeUpdated(true);
    }

    /** From the upper left corner of each box, line by line, as other apps write them and not as the standard says. */
    private static float[] quads(List<PdfRect> boxes, PDRectangle shown) {
        float[] quads = new float[boxes.size() * 8];
        int i = 0;
        for (PdfRect box : boxes) {
            float left = (float) (shown.getLowerLeftX() + box.x());
            float right = (float) (left + box.width());
            float top = (float) (shown.getUpperRightY() - box.y());
            float bottom = (float) (top - box.height());
            for (float each : new float[]{left, top, right, top, left, bottom, right, bottom}) {
                quads[i++] = each;
            }
        }
        return quads;
    }
}
