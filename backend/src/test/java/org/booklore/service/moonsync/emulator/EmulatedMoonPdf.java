package org.booklore.service.moonsync.emulator;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfBook;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;
import org.booklore.service.moonsync.position.pdf.PdfRect;
import org.booklore.service.moonsync.store.MoonStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.DeflaterOutputStream;

/**
 * What Moon+ does with the highlights of a PDF, by "Highlights in a PDF" in {@code docs/moon-sync/moon-format-reference.md}: it has them in a list, which goes to its highlight file, and in the PDF, which
 * is what its pages show. It never compares the two.
 *
 * <p>What was downloaded under another name is another book, with a list of its own. All times are the phone's.
 */
public final class EmulatedMoonPdf {

    private static final int OPACITY = 0x77000000;
    /** In characters; Moon+ uploads only what is longer. */
    private static final int SHORTEST_UPLOAD = 10;

    private final MoonStore cloud;
    /** By file name, as Moon+ keeps its lists by path. */
    private final Map<String, Copy> copies = new HashMap<>();
    private Copy open;
    private long clock = System.currentTimeMillis();

    public EmulatedMoonPdf(MoonStore cloud) {
        this.cloud = cloud;
    }

    /** A highlight on a page of the phone. */
    public record Shown(int page, String text, int type, int color, String note) {
    }

    private record Drawn(String name, int page, Range range, Shown shown) {
    }

    private static final class Copy {

        private final String name;
        private final List<MoonPdfNote> list = new ArrayList<>();
        private final StringBuilder deleted = new StringBuilder();
        private List<Drawn> drawn = new ArrayList<>();
        private Path text;
        private int pages;
        private long changedAt;
        private boolean isToBeUploaded;

        private Copy(String name) {
            this.name = name;
        }
    }

    /** Copied to the phone, or downloaded: written over a file of the same name, whose list stays. */
    public void put(String name, Path pdf) {
        Copy copy = copies.computeIfAbsent(name, Copy::new);
        copy.text = pdf;
        copy.drawn = annotationsIn(pdf);
        copy.changedAt = now();
        try (PdfBook book = PdfBook.open(pdf)) {
            copy.pages = book.pageCount();
        }
    }

    /** {@code PDFReader.pdfCreateNotesFromText}, {@code pdfUpdateNotesToFile}, {@code A.addNote}. */
    public void open(String name) {
        open = copies.get(name);
        // It only says what was deleted until the book is opened again.
        open.deleted.setLength(0);
        MoonPdfAnnotationFile file = cloud.read(name + ".an").map(MoonAnnotationFile::unpack).map(MoonPdfAnnotationFile::parseText).orElse(null);
        if (file == null || file.pages().isEmpty() || file.pages().getAsInt() != open.pages) {
            return;
        }
        long changedAt = open.changedAt;
        for (MoonPdfNote note : file.notes()) {
            if (open.list.stream().noneMatch(each -> each.page() == note.page() && each.start() == note.start())) {
                open.list.add(new MoonPdfNote(note.page(), now(), note.start(), note.end(), note.color(), note.type(), note.note(), note.text(), note.bookmark()));
                open.isToBeUploaded = true;
            }
            // Also one that is in the list already.
            if (note.time() > changedAt && open.drawn.stream().noneMatch(each -> isThere(each, note))) {
                draw(note);
            }
        }
    }

    private static boolean isThere(Drawn each, MoonPdfNote note) {
        return each.page() == note.page() && (each.name().equals(String.valueOf(note.text().hashCode()))
                || each.range().first() >= note.start() - 1 && each.range().last() <= note.end() + 2);
    }

    private void draw(MoonPdfNote note) {
        open.drawn.add(new Drawn(String.valueOf(note.text().hashCode()), note.page(), new Range(note.start(), note.end()),
                new Shown(note.page(), note.text().strip(), note.type(), note.color() & 0xFFFFFF, note.note())));
        open.changedAt = now();
    }

    /** @param text with a blank before or behind it, if that was selected, too */
    public void highlight(int page, String text, int color, String note) {
        Range letters = withText(page, each -> each.text().inMoon(each.text().find(text, 0).orElseThrow()).orElseThrow());
        Range range = new Range(letters.first() - (text.startsWith(" ") ? 1 : 0), letters.last() + (text.endsWith(" ") ? 1 : 0));
        MoonPdfNote made = new MoonPdfNote(page, now(), range.first(), range.last(), OPACITY | color, MoonPdfNote.HIGHLIGHT, note, text, "");
        open.list.add(made);
        draw(made);
        open.isToBeUploaded = true;
    }

    /** Whoever taps a highlight sees the one on the page. */
    public void editNote(Shown shown, String note) {
        Drawn on = drawn(shown);
        redraw(on, new Shown(on.page(), shown.text(), shown.type(), shown.color(), note));
        open.list.replaceAll(each -> each.page() == on.page() && each.start() == on.range().first()
                ? new MoonPdfNote(each.page(), now(), each.start(), each.end(), each.color(), each.type(), note, each.text(), "") : each);
        open.isToBeUploaded = true;
    }

    /** Which its list, and so its file, never gets to know. */
    public void recolor(Shown shown, int color) {
        redraw(drawn(shown), new Shown(shown.page(), shown.text(), shown.type(), color, shown.note()));
    }

    public void delete(Shown shown) {
        Drawn on = drawn(shown);
        open.drawn.remove(on);
        open.changedAt = now();
        open.list.stream().filter(each -> each.page() == on.page() && each.start() == on.range().first()).toList().forEach(each -> {
            open.list.remove(each);
            open.deleted.append("#\n0\n").append(open.name).append("\n/sdcard/").append(open.name).append("\n/sdcard/").append(open.name.toLowerCase()).append('\n').append(each.start()).append('\n').append(each.end())
                    .append('\n').append(each.page()).append("\n0\n").append(each.color()).append('\n').append(each.time()).append("\n\n\n0\n0\n0\n*DELETED*\n");
        });
        open.isToBeUploaded = true;
    }

    private Drawn drawn(Shown shown) {
        return open.drawn.stream().filter(each -> each.shown().equals(shown)).findFirst().orElseThrow();
    }

    private void redraw(Drawn before, Shown after) {
        open.drawn.set(open.drawn.indexOf(before), new Drawn(before.name(), before.page(), before.range(), after));
        open.changedAt = now();
    }

    /** Left with the home button first, so that nothing is missing. */
    public void close() {
        upload(open.list);
    }

    /**
     * With the back button, and the reader is gone before the position is uploaded: no highlights are found then, and Moon+ forgets that there was something to upload
     * ({@code Sync.uploadCloudNoteFile}, {@code BookDb.exportNotesToText}).
     */
    public void closeInHaste() {
        upload(List.of());
    }

    private void upload(List<MoonPdfNote> found) {
        // Without any there is no number of pages either (PDFReader.pdfCreateTextFromNotes).
        String text = (found.isEmpty() ? "" : MoonPdfAnnotationFile.of(open.pages, found).toText()) + open.deleted;
        if (open.isToBeUploaded && text.length() > SHORTEST_UPLOAD) {
            cloud.write(open.name + ".an", packed(text));
        }
        open.isToBeUploaded = false;
        open = null;
    }

    /** On the pages of the open book. */
    public List<Shown> shown() {
        return open.drawn.stream().map(Drawn::shown).toList();
    }

    /** In the list of the open book. */
    public int listed() {
        return open.list.size();
    }

    private long now() {
        clock = Math.max(clock + 1, System.currentTimeMillis());
        return clock;
    }

    private <T> T withText(int page, Function<PdfPage, T> look) {
        try (PdfBook book = PdfBook.open(open.text)) {
            return look.apply(book.page(page).orElseThrow());
        }
    }

    private static List<Drawn> annotationsIn(Path pdf) {
        List<Drawn> found = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf.toFile()); PdfBook book = PdfBook.open(pdf)) {
            for (int number = 0; number < document.getNumberOfPages(); number++) {
                for (PDAnnotation each : document.getPage(number).getAnnotations()) {
                    if (each instanceof PDAnnotationTextMarkup markup) {
                        found.add(drawn(markup, number, document.getPage(number), book.page(number).orElseThrow()));
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }

    private static Drawn drawn(PDAnnotationTextMarkup markup, int number, PDPage page, PdfPage text) {
        PDRectangle crop = page.getCropBox();
        float[] quads = markup.getQuadPoints();
        List<PdfRect> boxes = new ArrayList<>();
        for (int i = 0; i < quads.length; i += 8) {
            boxes.add(new PdfRect(quads[i] - crop.getLowerLeftX(), crop.getUpperRightY() - quads[i + 1], quads[i + 2] - quads[i], quads[i + 1] - quads[i + 5]));
        }
        Range range = text.passage(boxes).orElseThrow();
        int type = switch (markup.getSubtype()) {
            case "Highlight" -> 0;
            case "Underline" -> 1;
            case "StrikeOut" -> 2;
            default -> 3;
        };
        try {
            return new Drawn(markup.getAnnotationName(), number, text.text().inMoon(range).orElse(range),
                    new Shown(number, text.text().text(range), type, markup.getColor().toRGB(), markup.getContents() == null ? "" : markup.getContents()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] packed(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream zip = new DeflaterOutputStream(out)) {
            zip.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
