package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonHighlightChanges;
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

    /** How much further a highlight of Moon+'s may reach to be the same for it ({@code PDFReader.pdfHasAnnotFromPDFNote}). */
    private static final int SAME_START = 1;
    private static final int SAME_END = 2;

    private final List<MoonPdfNote> notes = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> sent = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> notSent = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> notPutBack = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> putRight = new ArrayList<>();
    private final LeftOutHighlights leftOut = new LeftOutHighlights();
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
            if (row != null && isToBePutBack(row, file) && !sending.putBack(highlight, row)) {
                // Now it isn't certain any more that the phone has it.
                row.setUnconfirmed(true);
                sending.notPutBack.add(row);
            }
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

    /** The phone has it, but didn't find it when it uploaded a deletion. */
    private static boolean isToBePutBack(MoonPdfHighlightEntity row, MoonPdfAnnotationFile file) {
        return file.isOnlyDeletions() && row.isInMoonsFile() && !row.isUnconfirmed()
                && file.deleted().stream().noneMatch(each -> MoonPdfHighlightPlan.isAtPlaceOf(each, row));
    }

    /**
     * As Moon+ had it, also when another is in its way: Moon+ has both. With its time, too: of one that is newer than the PDF, Moon+ looks for the mark in the PDF, and could miss it and draw another
     * ({@code PDFReader.pdfUpdateNotesToFile}).
     */
    private boolean putBack(PdfReaderHighlight highlight, MoonPdfHighlightEntity row) {
        Place place = placeInMoon(highlight, row).orElse(null);
        if (place == null) {
            return false;
        }
        notes.add(note(highlight, place, row.getMoonTime()));
        isChanged = true;
        return true;
    }

    private static MoonPdfNote note(PdfReaderHighlight highlight, Place place, long time) {
        MoonHighlightContent content = highlight.content();
        return new MoonPdfNote(highlight.page(), time, place.range().first(), place.range().last(), color(content, opacity(content)), MoonPdfHighlightPlan.typeInMoon(content.style()),
                content.note(), place.text(), "");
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
        if (row.isUnconfirmed()) {
            // The phone can take this version from the file, which is no change of its own then.
            row.setLookHash(ours.content().lookHash());
            row.setNoteHash(ours.content().noteHash());
            putRight.add(row);
        }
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

    /** As Moon+ counts it. */
    private record Place(Range range, String text) {
    }

    /** Moon+'s own, which can have a blank at its ends, if it had the highlight before. By another one it wouldn't be recognised in Moon+'s next file. */
    private static Optional<Place> placeInMoon(PdfReaderHighlight highlight, MoonPdfHighlightEntity row) {
        return Optional.ofNullable(highlight.text()).filter(text -> row.isInMoonsFile() && row.hasMoonTime() && MoonPdfHighlightPlan.textHash(text).equals(row.getTextHash()))
                .map(text -> new Place(new Range(row.getFirstChar(), row.getLastChar()), text));
    }

    private static Optional<Place> placeHere(PdfReaderHighlight highlight, IntFunction<Optional<PdfPage>> book) {
        return book.apply(highlight.page()).flatMap(page -> page.passage(highlight.boxes()).flatMap(passage -> page.text().inMoon(passage).map(range -> new Place(range, page.text().text(passage)))));
    }

    private void add(PdfReaderHighlight highlight, MoonPdfHighlightEntity row, IntFunction<Optional<PdfPage>> book, long matchId, long bookId, long now) {
        Place place = placeInMoon(highlight, row).or(() -> placeHere(highlight, book)).orElse(null);
        if (place == null) {
            leaveOut(highlight, row, matchId, bookId, MoonHighlightProblem.NO_PLACE);
            return;
        }
        Range inMoon = place.range();
        String text = place.text();
        if (notes.stream().anyMatch(note -> isInTheWay(note, highlight.page(), inMoon, text))) {
            leaveOut(highlight, row, matchId, bookId, MoonHighlightProblem.OCCUPIED);
            return;
        }
        MoonHighlightContent content = highlight.content();
        notes.add(note(highlight, place, now));
        boolean isNewThere = row.getMoonTime() == null;
        boolean wasSent = row.getTextHash() != null && row.isInMoonsFile();
        if (isNewThere && !wasSent) {
            // Else the phone has it in its PDF, and doesn't draw it once more, or can have taken what was sent before.
            row.setOnPhone(content.lookHash(), content.noteHash());
        }
        if (isNewThere || !row.isInMoonsFile()) {
            row.setLookHash(content.lookHash());
            row.setNoteHash(content.noteHash());
        }
        row.setMatchId(matchId);
        row.setBookId(bookId);
        row.setAnnotationId(highlight.id());
        row.setPage(highlight.page());
        row.setFirstChar(inMoon.first());
        row.setLastChar(inMoon.last());
        row.setTextHash(MoonPdfHighlightPlan.textHash(text));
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
            MoonPdfHighlightEntity unsent = MoonPdfHighlightEntity.notInMoonsFile(matchId, bookId, highlight.id(), highlight.page(), MoonHighlightKey.hash(highlight.id()),
                    highlight.content().lookHash(), highlight.content().noteHash());
            unsent.setPhoneGone(true);
            notSent.add(unsent);
        }
        leftOut.add(highlight.text() == null ? "" : highlight.text().strip().replaceAll("\\s+", " "), problem);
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

    /** Those of Moon+'s that its file lacks, and that couldn't be put back. To be saved before the file is written: in Grimmory's own file, one that is missing counts as deleted. */
    List<MoonPdfHighlightEntity> notPutBack() {
        return notPutBack;
    }

    /** Those that the phone may not have read yet, and that are in the file as they are here now. To be saved like {@link #sent}. */
    List<MoonPdfHighlightEntity> putRight() {
        return putRight;
    }

    boolean isToBeWritten() {
        return isChanged;
    }

    MoonHighlightChanges changes() {
        return new MoonHighlightChanges(sent.size(), 0, 0, 0, 0, 0, leftOut.count(), leftOut.examples());
    }
}
