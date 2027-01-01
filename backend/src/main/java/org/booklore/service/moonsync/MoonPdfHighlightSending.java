package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

/**
 * What of Grimmory's highlights in a PDF goes into Moon+'s file. Moon+ only takes new ones from it. What was changed or deleted here is put right in there all
 * the same: a copy of the book that the phone downloads under another name starts with what the file says.
 */
final class MoonPdfHighlightSending {

    private static final int EXAMPLES = 5;
    private static final int EXAMPLE_LENGTH = 80;
    /** How much further a highlight of Moon+'s may reach to be the same for it ({@code PDFReader.pdfHasAnnotFromPDFNote}). */
    private static final int SAME_START = 1;
    private static final int SAME_END = 2;

    private final List<MoonPdfNote> notes = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> sent = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> notSent = new ArrayList<>();
    private final List<LeftOut> leftOut = new ArrayList<>();
    private boolean isChanged;

    private MoonPdfHighlightSending() {
    }

    /**
     * @param known of the link, after {@link MoonPdfHighlightPlan}
     * @param here  Grimmory's highlights in the book, the same
     * @param book  its pages, from 0
     * @param now   Moon+ doesn't draw a highlight that is older than the PDF on the phone
     */
    static MoonPdfHighlightSending of(MoonPdfAnnotationFile file, List<MoonPdfHighlightEntity> known, List<PdfReaderHighlight> here, IntFunction<Optional<PdfPage>> book,
                                      long matchId, long bookId, long now) {
        MoonPdfHighlightSending sending = new MoonPdfHighlightSending();
        Map<String, PdfReaderHighlight> byId = here.stream().collect(Collectors.toMap(PdfReaderHighlight::id, Function.identity(), (one, _) -> one));
        Map<String, MoonPdfHighlightEntity> rows = new HashMap<>();
        known.forEach(one -> rows.put(one.getAnnotationId(), one));
        for (MoonPdfNote note : file.notes()) {
            sending.putRight(note, known, byId);
        }
        for (PdfReaderHighlight highlight : here) {
            MoonPdfHighlightEntity row = rows.get(highlight.id());
            // One that was sent and is gone again: the phone wrote its file before it had read Grimmory's.
            if (row == null || !row.isInMoonsFile() || row.isUnconfirmed() && sending.notes.stream().noneMatch(note -> isOf(note, row))) {
                sending.add(highlight, row == null ? new MoonPdfHighlightEntity() : row, book, matchId, bookId, now);
            }
        }
        return sending;
    }

    private static boolean isOf(MoonPdfNote note, MoonPdfHighlightEntity row) {
        return note.isHighlight() && note.page() == row.getPage() && note.start() == row.getFirstChar() && MoonPdfHighlightPlan.textHash(note.text()).equals(row.getTextHash());
    }

    private void putRight(MoonPdfNote note, List<MoonPdfHighlightEntity> known, Map<String, PdfReaderHighlight> here) {
        MoonPdfHighlightEntity row = known.stream().filter(one -> isOf(note, one)).findFirst().orElse(null);
        if (row == null) {
            notes.add(note);
            return;
        }
        PdfReaderHighlight ours = here.get(row.getAnnotationId());
        if (ours == null) {
            isChanged = true;
            return;
        }
        MoonHighlightContent theirs = MoonPdfHighlightPlan.inMoon(note);
        if (theirs.equals(ours.content())) {
            notes.add(note);
            return;
        }
        isChanged = true;
        boolean isSameStyle = theirs.style().equals(ours.content().style());
        notes.add(new MoonPdfNote(note.page(), note.time(), note.start(), note.end(), color(ours.content(), isSameStyle ? note.color() & 0xFF000000 : opacity(ours.content())),
                MoonPdfHighlightPlan.typeInMoon(ours.content().style()), ours.content().note(), note.text(), ""));
    }

    private static int opacity(MoonHighlightContent content) {
        return content.style().equals("highlight") ? MoonHighlightContent.HIGHLIGHT_OPACITY : 0xFF000000;
    }

    private static int color(MoonHighlightContent content, int opacity) {
        return opacity | Integer.parseInt(content.color().substring(1), 16);
    }

    private void add(PdfReaderHighlight highlight, MoonPdfHighlightEntity row, IntFunction<Optional<PdfPage>> book, long matchId, long bookId, long now) {
        PdfPage page = book.apply(highlight.page()).orElse(null);
        Range passage = page == null ? null : page.passage(highlight.boxes()).orElse(null);
        Range inMoon = passage == null ? null : page.text().inMoon(passage).orElse(null);
        if (inMoon == null) {
            leaveOut(highlight, row, matchId, bookId, MoonHighlightProblem.NO_PLACE);
            return;
        }
        String text = page.text().text(passage);
        if (notes.stream().anyMatch(note -> isInTheWay(note, highlight.page(), inMoon, text))) {
            leaveOut(highlight, row, matchId, bookId, MoonHighlightProblem.OCCUPIED);
            return;
        }
        MoonHighlightContent content = highlight.content();
        notes.add(new MoonPdfNote(highlight.page(), now, inMoon.first(), inMoon.last(), color(content, opacity(content)), MoonPdfHighlightPlan.typeInMoon(content.style()),
                content.note(), text, ""));
        if (row.getId() == null || row.isInMoonsFile() || row.isPhoneGone()) {
            // Else it came with the PDF, and Moon+ doesn't draw it once more.
            row.setOnPhone(content.lookHash(), content.noteHash());
        }
        row.setMatchId(matchId);
        row.setBookId(bookId);
        row.setAnnotationId(highlight.id());
        row.setPage(highlight.page());
        row.setFirstChar(inMoon.first());
        row.setLastChar(inMoon.last());
        row.setTextHash(MoonPdfHighlightPlan.textHash(text));
        row.setLookHash(content.lookHash());
        row.setNoteHash(content.noteHash());
        row.setUnconfirmed(true);
        sent.add(row);
        isChanged = true;
    }

    /**
     * Moon+ has one highlight for each start, and takes one for drawn already that has the same text as another on the page, or goes around it ({@code
     * PDFReader.pdfCreateNotesFromText}, {@code pdfHasAnnotFromPDFNote}).
     */
    private static boolean isInTheWay(MoonPdfNote note, int page, Range range, String text) {
        if (!note.isHighlight() || note.page() != page) {
            return false;
        }
        boolean isInside = note.start() >= range.first() - SAME_START && note.end() <= range.last() + SAME_END;
        return note.start() == range.first() || isInside || Objects.equals(note.text(), text);
    }

    private void leaveOut(PdfReaderHighlight highlight, MoonPdfHighlightEntity row, long matchId, long bookId, MoonHighlightProblem problem) {
        if (row.getId() == null) {
            remember(row, highlight, matchId, bookId);
            row.setPhoneGone(true);
            notSent.add(row);
        }
        String text = highlight.text() == null ? "" : highlight.text().strip().replaceAll("\\s+", " ");
        leftOut.add(new LeftOut(text.length() > EXAMPLE_LENGTH ? text.substring(0, EXAMPLE_LENGTH) : text, problem));
    }

    /** One that Moon+'s file doesn't have. */
    static void remember(MoonPdfHighlightEntity row, PdfReaderHighlight highlight, long matchId, long bookId) {
        MoonHighlightContent content = highlight.content();
        row.setMatchId(matchId);
        row.setBookId(bookId);
        row.setAnnotationId(highlight.id());
        row.setPage(highlight.page());
        row.setNotInMoonsFile(MoonHighlightKey.hash(highlight.id()));
        row.setLookHash(content.lookHash());
        row.setNoteHash(content.noteHash());
        row.setOnPhone(content.lookHash(), content.noteHash());
    }

    /** What the file is to have then, in its order. */
    List<MoonPdfNote> notes() {
        return notes;
    }

    /** With their rows, to be saved once the file is written. */
    List<MoonPdfHighlightEntity> sent() {
        return sent;
    }

    /** Those that were left out for the first time. */
    List<MoonPdfHighlightEntity> notSent() {
        return notSent;
    }

    boolean isToBeWritten() {
        return isChanged;
    }

    MoonHighlightChanges changes() {
        return new MoonHighlightChanges(sent.size(), 0, 0, 0, 0, 0, leftOut.size(), leftOut.stream().limit(EXAMPLES).toList());
    }
}
