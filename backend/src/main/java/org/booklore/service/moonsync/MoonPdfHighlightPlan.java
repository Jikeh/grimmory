package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile.Deletion;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;
import org.booklore.service.moonsync.position.pdf.PdfRect;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntFunction;

/**
 * What is to be done to bring Moon+'s highlights in a PDF to Grimmory. Only works it out, from both sides as they are now and what is known of the last time.
 *
 * <p>Moon+ never takes a change or a deletion for a highlight that it has, and goes on sending its own version. So a record that says what it said before
 * is no news, whatever Grimmory has by now.
 */
final class MoonPdfHighlightPlan {

    private static final int EXAMPLES = 5;
    private static final int EXAMPLE_LENGTH = 80;
    private static final String[] STYLES = {"highlight", "underline", "strikethrough", "squiggly"};

    /**
     * @param takesOver whether anything may be made or changed in Grimmory
     * @param deletes   whether anything may be deleted in Grimmory
     * @param pages     of Grimmory's PDF
     * @param isMoons   whether Moon+ wrote the file, and not Grimmory, which has read everything that was in there before
     */
    record Source(boolean takesOver, boolean deletes, long matchId, long bookId, int pages, boolean isMoons) {
    }

    private record Key(int page, int first, String textHash) {

        static Key of(MoonPdfNote note) {
            return new Key(note.page(), note.start(), MoonPdfHighlightPlan.textHash(note.text()));
        }

        static Key of(MoonPdfHighlightEntity known) {
            return new Key(known.getPage(), known.getFirstChar(), known.getTextHash());
        }
    }

    private final Source source;
    private final IntFunction<Optional<PdfPage>> book;
    private final ObjectMapper mapper;
    private final Map<String, PdfReaderHighlight> here = new LinkedHashMap<>();
    private final Map<Key, MoonPdfHighlightEntity> known = new HashMap<>();
    private final Map<String, MoonPdfHighlightEntity> notInFile = new HashMap<>();
    private final Set<String> mapped = new HashSet<>();

    private final List<JsonNode> created = new ArrayList<>();
    private final List<JsonNode> updated = new ArrayList<>();
    private final List<String> deleted = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> toSave = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> toForget = new ArrayList<>();
    private final List<LeftOut> leftOut = new ArrayList<>();
    private int changed;
    private int replaced;
    private int kept;
    private int paired;

    private MoonPdfHighlightPlan(Source source, IntFunction<Optional<PdfPage>> book, ObjectMapper mapper) {
        this.source = source;
        this.book = book;
        this.mapper = mapper;
    }

    /**
     * @param file  Moon+'s
     * @param known of this link. Changed by this plan, but only to be saved with the rest of it
     * @param here  Grimmory's highlights in the book
     * @param book  its pages, from 0
     */
    static MoonPdfHighlightPlan of(MoonPdfAnnotationFile file, List<MoonPdfHighlightEntity> known, List<PdfReaderHighlight> here, IntFunction<Optional<PdfPage>> book,
                                   Source source, ObjectMapper mapper) {
        MoonPdfHighlightPlan plan = new MoonPdfHighlightPlan(source, book, mapper);
        here.forEach(each -> plan.here.put(each.id(), each));
        for (MoonPdfHighlightEntity one : known) {
            if (one.getBookId() == source.bookId() && one.isInMoonsFile()) {
                plan.known.put(Key.of(one), one);
                plan.mapped.add(one.getAnnotationId());
            } else if (one.getBookId() == source.bookId() && (plan.here.containsKey(one.getAnnotationId()) || !one.isPhoneGone())) {
                plan.notInFile.put(one.getAnnotationId(), one);
            } else if (one.getBookId() == source.bookId()) {
                // Neither side has it.
                plan.toForget.add(one);
            } else {
                // The file is in another book now, which never had it.
                plan.toForget.add(one);
            }
        }
        plan.look(file);
        return plan;
    }

    private void look(MoonPdfAnnotationFile file) {
        boolean isSameEdition = file.pages().isEmpty() || file.pages().getAsInt() == source.pages();
        Set<Key> seen = new HashSet<>();
        for (MoonPdfNote note : file.notes()) {
            // Moon+ can have the same one twice.
            if (!note.isHighlight() || !seen.add(Key.of(note))) {
                continue;
            }
            MoonPdfHighlightEntity before = known.get(Key.of(note));
            if (before != null) {
                lookAgain(note, before);
            } else if (source.takesOver()) {
                if (isSameEdition) {
                    lookFirst(note);
                } else {
                    leaveOut(note, MoonHighlightProblem.OTHER_TEXT);
                }
            }
        }
        for (Deletion deletion : file.deleted()) {
            known.entrySet().stream().filter(each -> !seen.contains(each.getKey())).map(Map.Entry::getValue)
                    .filter(each -> each.getPage() == deletion.page() && each.getFirstChar() == deletion.start() && each.getLastChar() == deletion.end())
                    .findFirst().ifPresent(this::deletedThere);
        }
    }

    // ---- One that is known ----

    private void lookAgain(MoonPdfNote note, MoonPdfHighlightEntity before) {
        if (!source.isMoons()) {
            // It is as Grimmory put it, and says nothing of the phone.
            return;
        }
        MoonHighlightContent theirs = inMoon(note);
        // A copy that was downloaded anew begins with what Grimmory put into it.
        boolean isLookNews = !theirs.lookHash().equals(before.getLookHash()) && !theirs.lookHash().equals(before.getPhoneLook());
        boolean isNoteNews = !theirs.noteHash().equals(before.getNoteHash()) && !theirs.noteHash().equals(before.getPhoneNote());
        boolean isConfirmed = before.isUnconfirmed();
        if (!isLookNews && !isNoteNews && !isConfirmed) {
            return;
        }
        if ((isLookNews || isNoteNews) && !source.takesOver()) {
            // It stays news for when that is turned on.
            return;
        }
        before.setUnconfirmed(false);
        toSave.add(before);
        before.setLookHash(theirs.lookHash());
        before.setNoteHash(theirs.noteHash());
        // A change in Moon+ is in its PDF, too.
        if (isLookNews) {
            before.setPhoneLook(theirs.lookHash());
        }
        if (isNoteNews) {
            before.setPhoneNote(theirs.noteHash());
        }
        if (!isLookNews && !isNoteNews) {
            return;
        }
        before.setPhoneGone(false);
        PdfReaderHighlight ours = here.get(before.getAnnotationId());
        if (ours == null) {
            // It was deleted here, and then changed on the phone: someone still wants it there. Made anew, as what else it had is gone.
            makeFor(note, before);
            return;
        }
        boolean isTheirs = isLater(note, ours);
        MoonHighlightContent wanted = new MoonHighlightContent(isLookNews && isTheirs ? theirs.color() : ours.content().color(), isLookNews && isTheirs ? theirs.style() : ours.content().style(),
                isNoteNews && isTheirs ? theirs.note() : ours.content().note());
        if (wanted.equals(ours.content())) {
            if (!isTheirs) {
                kept++;
            }
            return;
        }
        updated.add(ours.with(wanted, Instant.ofEpochMilli(note.time())));
        changed++;
    }

    /** Without a time of Grimmory's it can only be one from before it wrote that down. */
    private static boolean isLater(MoonPdfNote note, PdfReaderHighlight ours) {
        return ours.changedAt() == null || note.time() >= ours.changedAt().toEpochMilli();
    }

    private void deletedThere(MoonPdfHighlightEntity before) {
        PdfReaderHighlight ours = here.get(before.getAnnotationId());
        if (ours == null) {
            toForget.add(before);
            return;
        }
        if (!source.deletes()) {
            return;
        }
        // What someone changed here since stays. Without its row it is one that only Grimmory has.
        if (ours.content().lookHash().equals(before.getPhoneLook()) && ours.content().noteHash().equals(before.getPhoneNote())) {
            deleted.add(ours.id());
        } else {
            kept++;
        }
        toForget.add(before);
    }

    // ---- One that isn't ----

    private record Place(PdfPage page, Range range) {
    }

    private Optional<Place> place(MoonPdfNote note) {
        return book.apply(note.page()).flatMap(page -> page.text().find(note.text(), note.start()).map(range -> new Place(page, range)));
    }

    private void lookFirst(MoonPdfNote note) {
        Place place = place(note).orElse(null);
        if (place == null) {
            leaveOut(note, MoonHighlightProblem.OTHER_TEXT);
            return;
        }
        List<PdfRect> boxes = place.page().boxes(place.range());
        if (boxes.isEmpty()) {
            leaveOut(note, MoonHighlightProblem.NO_PLACE);
            return;
        }
        PdfReaderHighlight same = here.values().stream().filter(each -> each.page() == note.page() && !mapped.contains(each.id()))
                .filter(each -> place.page().passage(each.boxes()).filter(place.range()::equals).isPresent()).findFirst().orElse(null);
        if (same != null) {
            pair(note, same);
            return;
        }
        make(note, place, boxes, new MoonPdfHighlightEntity());
    }

    private void makeFor(MoonPdfNote note, MoonPdfHighlightEntity row) {
        Place place = place(note).orElse(null);
        List<PdfRect> boxes = place == null ? List.of() : place.page().boxes(place.range());
        if (boxes.isEmpty()) {
            leaveOut(note, MoonHighlightProblem.OTHER_TEXT);
            return;
        }
        make(note, place, boxes, row);
    }

    private void make(MoonPdfNote note, Place place, List<PdfRect> boxes, MoonPdfHighlightEntity row) {
        MoonHighlightContent theirs = inMoon(note);
        // The same each time, so that one whose row couldn't be saved isn't made twice.
        String id = UUID.nameUUIDFromBytes(("moon-" + source.matchId() + "-" + note.page() + "-" + note.start() + "-" + textHash(note.text()) + "-" + note.time()).getBytes(StandardCharsets.UTF_8)).toString();
        created.add(PdfReaderHighlight.make(mapper, id, note.page(), boxes, theirs, place.page().text().text(place.range()), Instant.ofEpochMilli(note.time())));
        remember(row, note, id, theirs);
    }

    /** It was on both sides before they were synced. */
    private void pair(MoonPdfNote note, PdfReaderHighlight ours) {
        MoonHighlightContent theirs = inMoon(note);
        mapped.add(ours.id());
        remember(Optional.ofNullable(notInFile.get(ours.id())).orElseGet(MoonPdfHighlightEntity::new), note, ours.id(), theirs);
        MoonHighlightContent wanted = isLater(note, ours) ? theirs.orNoteOf(ours.content()) : ours.content().orNoteOf(theirs);
        if (wanted.equals(ours.content())) {
            paired++;
        } else {
            updated.add(ours.with(wanted, Instant.ofEpochMilli(note.time())));
            replaced++;
        }
    }

    private void remember(MoonPdfHighlightEntity row, MoonPdfNote note, String annotationId, MoonHighlightContent theirs) {
        row.setMatchId(source.matchId());
        row.setBookId(source.bookId());
        row.setAnnotationId(annotationId);
        row.setPage(note.page());
        row.setFirstChar(note.start());
        row.setLastChar(note.end());
        row.setTextHash(textHash(note.text()));
        row.setLookHash(theirs.lookHash());
        row.setNoteHash(theirs.noteHash());
        row.setPhoneLook(theirs.lookHash());
        row.setPhoneNote(theirs.noteHash());
        row.setPhoneGone(false);
        row.setUnconfirmed(false);
        if (!toSave.contains(row)) {
            toSave.add(row);
        }
    }

    private void leaveOut(MoonPdfNote note, MoonHighlightProblem problem) {
        String text = note.text().strip().replaceAll("\\s+", " ");
        leftOut.add(new LeftOut(text.length() > EXAMPLE_LENGTH ? text.substring(0, EXAMPLE_LENGTH) : text, problem));
    }

    static MoonHighlightContent inMoon(MoonPdfNote note) {
        String style = note.type() >= 0 && note.type() < STYLES.length ? STYLES[note.type()] : STYLES[0];
        return new MoonHighlightContent(String.format(Locale.ROOT, "#%06X", note.color() & 0xFFFFFF), style, PdfReaderHighlight.noteInMoon(note.note()));
    }

    static int typeInMoon(String style) {
        return Math.max(0, List.of(STYLES).indexOf(style));
    }

    /** Without what the two sides count differently. */
    static String textHash(String text) {
        return MoonHighlightKey.hash(text.replaceAll("[\\s-]", ""));
    }

    // ---- What came of it ----

    List<JsonNode> created() {
        return created;
    }

    List<JsonNode> updated() {
        return updated;
    }

    List<String> deleted() {
        return deleted;
    }

    List<MoonPdfHighlightEntity> toSave() {
        return toSave;
    }

    List<MoonPdfHighlightEntity> toForget() {
        return toForget;
    }

    boolean changesGrimmory() {
        return !created.isEmpty() || !updated.isEmpty() || !deleted.isEmpty();
    }

    MoonHighlightChanges changes() {
        return new MoonHighlightChanges(created.size(), changed, replaced, deleted.size(), kept, paired, leftOut.size(), leftOut.stream().limit(EXAMPLES).toList());
    }

    /**
     * Highlights that the phone shows in another way than Grimmory has them, or that it still has: what only another download of the PDF brings there.
     *
     * @param known of the link
     * @param here  Grimmory's highlights in the book
     * @param sends whether the phone is to have those that it never had
     */
    static long countOutdatedOnPhone(List<MoonPdfHighlightEntity> known, List<PdfReaderHighlight> here, boolean sends) {
        Map<String, PdfReaderHighlight> byId = new HashMap<>();
        here.forEach(each -> byId.put(each.id(), each));
        return known.stream().filter(one -> isForPhone(one, sends)).filter(one -> isOutdatedOnPhone(one, byId.get(one.getAnnotationId()))).count();
    }

    /** Whether the phone is to have one of Grimmory's highlights. */
    static boolean isForPhone(@Nullable MoonPdfHighlightEntity known, boolean sends) {
        return sends || known != null && (known.isInMoonsFile() || !known.isPhoneGone());
    }

    private static boolean isOutdatedOnPhone(MoonPdfHighlightEntity known, @Nullable PdfReaderHighlight ours) {
        if (ours == null) {
            return !known.isPhoneGone();
        }
        return known.isPhoneGone() || !ours.content().lookHash().equals(known.getPhoneLook()) || !ours.content().noteHash().equals(known.getPhoneNote());
    }
}
