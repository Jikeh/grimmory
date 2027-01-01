package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile.Deletion;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText;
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

    private static final String[] STYLES = {"highlight", "underline", "strikethrough", "squiggly"};

    /**
     * @param takesOver whether anything may be made or changed in Grimmory
     * @param deletes   whether anything may be deleted in Grimmory
     * @param sends     whether {@link MoonPdfHighlightSending} comes next
     * @param pages     of Grimmory's PDF
     * @param downloadedAt when Moon+ downloaded the PDF, in milliseconds; 0 when it didn't, or that isn't known
     * @param writer of the file
     */
    record Source(boolean takesOver, boolean deletes, boolean sends, long matchId, long bookId, int pages, long downloadedAt, Writer writer) {
    }

    enum Writer {
        MOON,
        /** Which had read everything that was in there before. */
        GRIMMORY,
        /** Grimmory, but there can be something of Moon+'s in it that nobody has read yet. */
        GRIMMORY_UNREAD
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
    /** Those that Moon+ has and had before, and of these the ones with the time that they had. */
    private final Set<Key> stillThere = new HashSet<>();
    private final Set<Key> withSameTime = new HashSet<>();

    private final List<JsonNode> created = new ArrayList<>();
    private final List<JsonNode> updated = new ArrayList<>();
    private final List<String> deleted = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> toSave = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> toForget = new ArrayList<>();
    private final List<MoonPdfHighlightEntity> deletedThere = new ArrayList<>();
    private final LeftOutHighlights leftOut = new LeftOutHighlights();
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
            boolean isOnASide = plan.here.containsKey(one.getAnnotationId()) || !one.isPhoneGone();
            if (one.getBookId() != source.bookId() || !one.isInMoonsFile() && !isOnASide) {
                // The file is in another book now, which never had it. Or neither side has it.
                plan.toForget.add(one);
            } else if (one.isInMoonsFile()) {
                plan.known.put(Key.of(one), one);
                plan.mapped.add(one.getAnnotationId());
            } else {
                plan.notInFile.put(one.getAnnotationId(), one);
            }
        }
        plan.known.values().forEach(plan::findRemade);
        plan.look(file);
        // Made anew here, and then deleted on the phone.
        plan.toSave.removeAll(plan.toForget);
        return plan;
    }

    private void look(MoonPdfAnnotationFile file) {
        boolean isSameEdition = file.pages().isEmpty() || file.pages().getAsInt() == source.pages();
        compareTimes(file);
        Map<Key, MoonPdfNote> notes = new LinkedHashMap<>();
        // Moon+ can have the same one twice, as when it was made anew after a download without it: its list still had the old one.
        file.notes().stream().filter(MoonPdfNote::isHighlight).forEach(note -> notes.merge(Key.of(note), note, (one, other) -> other.time() > one.time() ? other : one));
        for (MoonPdfNote note : notes.values()) {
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
        settleMissing(file, notes.keySet(), isSameEdition);
    }

    private void compareTimes(MoonPdfAnnotationFile file) {
        file.notes().stream().filter(MoonPdfNote::isHighlight).forEach(note -> Optional.ofNullable(known.get(Key.of(note))).filter(one -> !one.isUnconfirmed() && one.getMoonTime() != null)
                .ifPresent(one -> {
                    stillThere.add(Key.of(note));
                    if (one.getMoonTime() == note.time()) {
                        withSameTime.add(Key.of(note));
                    }
                }));
    }

    /**
     * Whether someone deleted a highlight on the phone, too, and made it there again. Moon+ gives all of them new times when it takes them from its file: on another phone, or
     * after it was installed again.
     */
    private boolean isRemade(MoonPdfNote note, MoonPdfHighlightEntity before) {
        boolean isLater = !before.isUnconfirmed() && before.getMoonTime() != null && note.time() > before.getMoonTime();
        boolean isOnlyOne = stillThere.stream().allMatch(Key.of(note)::equals);
        return isLater && (isOnlyOne || !withSameTime.isEmpty());
    }

    /** One that was deleted here, and then made anew on the same words: for Moon+ it is still the same one. */
    private void findRemade(MoonPdfHighlightEntity known) {
        if (here.containsKey(known.getAnnotationId())) {
            return;
        }
        here.values().stream().filter(each -> each.page() == known.getPage() && !mapped.contains(each.id()) && isAt(each, known)).findFirst().ifPresent(each -> {
            Optional.ofNullable(notInFile.remove(each.id())).ifPresent(toForget::add);
            mapped.add(each.id());
            known.setAnnotationId(each.id());
            // Grimmory took the first one out of the file.
            known.setUnconfirmed(true);
            if (known.hasMoonTime() && each.changedAt() != null) {
                // A deletion of the first one isn't of this one.
                known.setMoonTime(each.changedAt().toEpochMilli());
            }
            toSave.add(known);
        });
    }

    private boolean isAt(PdfReaderHighlight highlight, MoonPdfHighlightEntity known) {
        return book.apply(highlight.page()).flatMap(page -> page.passage(highlight.boxes()).filter(range -> {
            String text = page.text().text(range);
            return textHash(text).equals(known.getTextHash()) && page.text().find(text, known.getFirstChar()).filter(range::equals).isPresent();
        })).isPresent();
    }

    // ---- Deleted in Moon+ ----

    /**
     * Moon+ says what was deleted, but only until the book is opened there again. After that the highlight is just missing, as in other books ({@code MoonHighlightPlan.settleMissing}).
     * One that was only sent can also be missing because the phone hasn't read it yet.
     *
     * <p>A file of nothing but deletions says no more than these: when the reader is gone before Moon+ uploads, it finds none of the highlights that it has
     * ({@code BookDb.exportNotesToText}). The others are put back into it, or else it isn't certain any more that the phone has them: a copy of the book under another name takes its highlights
     * from the file.
     */
    private void settleMissing(MoonPdfAnnotationFile file, Set<Key> seen, boolean isSameEdition) {
        List<Map.Entry<Key, MoonPdfHighlightEntity>> surelyThere = known.entrySet().stream().filter(each -> !each.getValue().isUnconfirmed()).toList();
        boolean isAnyLeft = surelyThere.stream().anyMatch(each -> seen.contains(each.getKey()) || file.deleted().stream().anyMatch(deletion -> isOf(deletion, each.getValue())));
        boolean saysWhatIsLeft = !file.notes().isEmpty();
        boolean isPutBack = source.sends() && file.isOnlyDeletions();
        // A phone that lost all of them, as when Moon+ was installed again, didn't delete them.
        boolean isComplete = isSameEdition && saysWhatIsLeft && (isAnyLeft || surelyThere.size() == 1);
        // What was deleted here isn't in a file of Grimmory's, and the phone can still have it.
        List.copyOf(known.entrySet()).stream().filter(each -> !seen.contains(each.getKey())).map(Map.Entry::getValue)
                .filter(each -> source.writer() == Writer.MOON || here.containsKey(each.getAnnotationId())).forEach(missing -> {
            boolean isOnNeither = source.writer() == Writer.MOON && saysWhatIsLeft && missing.isUnconfirmed() && missing.getMoonTime() == null && !here.containsKey(missing.getAnnotationId());
            if (isOnNeither) {
                // It was deleted here before the phone had read it.
                toForget.add(missing);
            } else if (isComplete && !missing.isUnconfirmed() || file.deleted().stream().anyMatch(deletion -> isOf(deletion, missing))) {
                deletedThere(missing);
            } else if (source.sends() && source.writer() == Writer.MOON && here.containsKey(missing.getAnnotationId()) && file.deleted().stream().anyMatch(deletion -> isAtPlaceOf(deletion, missing))) {
                // An older one was deleted there, so the phone takes this one as new.
                MoonHighlightContent ours = here.get(missing.getAnnotationId()).content();
                missing.setMoonTime(null);
                missing.setLookHash(ours.lookHash());
                missing.setNoteHash(ours.noteHash());
                missing.setOnPhone(ours.lookHash(), ours.noteHash());
                toSave.add(missing);
            } else if (isSameEdition && !isPutBack && !missing.isUnconfirmed() && here.containsKey(missing.getAnnotationId())) {
                // To be sent again.
                missing.setUnconfirmed(true);
                toSave.add(missing);
            }
        });
    }

    private boolean isOf(Deletion deletion, MoonPdfHighlightEntity known) {
        return isAtPlaceOf(deletion, known) && (!known.isUnconfirmed() || isSince(deletion, known));
    }

    static boolean isAtPlaceOf(Deletion deletion, MoonPdfHighlightEntity known) {
        return known.getPage() == deletion.page() && known.getFirstChar() == deletion.start() && known.getLastChar() == deletion.end();
    }

    /** An older deletion is of a highlight that was there before. Moon+ gives the time of the highlight, which an edit here doesn't change. */
    private boolean isSince(Deletion deletion, MoonPdfHighlightEntity known) {
        if (known.hasMoonTime()) {
            return deletion.time() >= known.getMoonTime();
        }
        PdfReaderHighlight ours = here.get(known.getAnnotationId());
        return ours == null || ours.changedAt() == null || deletion.time() >= ours.changedAt().toEpochMilli();
    }

    private void deletedThere(MoonPdfHighlightEntity before) {
        PdfReaderHighlight ours = here.get(before.getAnnotationId());
        if (ours == null) {
            toForget.add(before);
            return;
        }
        if (!source.deletes()) {
            if (before.isUnconfirmed()) {
                // The phone had it, so it isn't sent again.
                before.setUnconfirmed(false);
                toSave.add(before);
            }
            return;
        }
        // What someone changed here since stays. Without its row it is one that only Grimmory has.
        if (ours.content().lookHash().equals(before.getPhoneLook()) && ours.content().noteHash().equals(before.getPhoneNote())) {
            deleted.add(ours.id());
            deletedThere.add(before);
        } else {
            kept++;
        }
        toForget.add(before);
    }

    // ---- One that is known ----

    private void lookAgain(MoonPdfNote note, MoonPdfHighlightEntity before) {
        if (source.writer() == Writer.GRIMMORY) {
            // It is as Grimmory put it, and says nothing of the phone.
            return;
        }
        MoonHighlightContent theirs = inMoon(note);
        // A copy that was downloaded anew begins with what Grimmory put into it.
        boolean isLookNews = !theirs.lookHash().equals(before.getLookHash()) && !theirs.lookHash().equals(before.getPhoneLook());
        boolean isNoteNews = !theirs.noteHash().equals(before.getNoteHash()) && !theirs.noteHash().equals(before.getPhoneNote());
        PdfReaderHighlight ours = here.get(before.getAnnotationId());
        boolean isFirstSeen = before.isUnconfirmed();
        boolean wasOnlySent = before.getMoonTime() == null;
        boolean isNews = !isReplacedByDownload(note, before, ours) && (isLookNews || isNoteNews || ours == null && isRemade(note, before));
        boolean isLater = before.getMoonTime() == null || note.time() != before.getMoonTime();
        if (!isNews && !isFirstSeen && !isLater) {
            return;
        }
        if (isNews && !source.takesOver()) {
            // It stays news for when that is turned on.
            return;
        }
        before.setUnconfirmed(false);
        toSave.add(before);
        before.setMoonTime(note.time());
        // Made again there on the same words, it can have a blank more.
        before.setLastChar(note.end());
        before.setLookHash(theirs.lookHash());
        before.setNoteHash(theirs.noteHash());
        if (!isNews || isFirstSeen && ours != null && theirs.equals(ours.content())) {
            if (wasOnlySent) {
                before.setOnPhone(theirs.lookHash(), theirs.noteHash());
            }
            // Else it took that from Grimmory's file, and goes on drawing what the PDF has.
            return;
        }
        boolean isMadeAnew = before.isPhoneGone() || !isLookNews && !isNoteNews;
        if (isInPdf(note) && isMadeAnew) {
            before.setOnPhone(theirs.lookHash(), theirs.noteHash());
        } else if (isInPdf(note)) {
            // What wasn't changed there can be another in the PDF than in Moon+'s list.
            before.setPhoneLook(isLookNews ? theirs.lookHash() : before.getPhoneLook());
            before.setPhoneNote(isNoteNews ? theirs.noteHash() : before.getPhoneNote());
        }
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

    /**
     * What the phone had taken from Grimmory's file without saying so, before it was changed or deleted here and the phone downloaded the PDF: that has the later version, and only Moon+'s list the
     * old one.
     */
    private boolean isReplacedByDownload(MoonPdfNote note, MoonPdfHighlightEntity before, @Nullable PdfReaderHighlight ours) {
        boolean cameWithPdf = before.getMoonTime() != null && before.getMoonTime() == 0;
        return before.isUnconfirmed() && cameWithPdf && !isInPdf(note) && (ours == null || !isLater(note, ours));
    }

    /** Moon+ writes what is made or changed there into its PDF, too. A download replaces that, and what Grimmory didn't know then is only in Moon+'s list. */
    private boolean isInPdf(MoonPdfNote note) {
        return note.time() >= source.downloadedAt();
    }

    /** Without a time of Grimmory's it can only be one from before it wrote that down. */
    private static boolean isLater(MoonPdfNote note, PdfReaderHighlight ours) {
        return ours.changedAt() == null || note.time() >= ours.changedAt().toEpochMilli();
    }

    // ---- One that isn't ----

    private record Place(PdfPage page, Range range, List<PdfRect> boxes) {
    }

    private Optional<Place> place(MoonPdfNote note) {
        return book.apply(note.page()).flatMap(page -> page.text().find(note.text(), note.start()).map(range -> new Place(page, range, page.boxes(range))));
    }

    private void lookFirst(MoonPdfNote note) {
        Place place = placeOrLeaveOut(note).orElse(null);
        if (place == null) {
            return;
        }
        PdfReaderHighlight same = here.values().stream().filter(each -> each.page() == note.page() && !mapped.contains(each.id()))
                .filter(each -> place.page().passage(each.boxes()).filter(place.range()::equals).isPresent()).findFirst().orElse(null);
        if (same != null) {
            pair(note, same);
            return;
        }
        MoonPdfHighlightEntity row = new MoonPdfHighlightEntity();
        lookFirstAtPhone(note, row);
        make(note, place, row);
    }

    private void makeFor(MoonPdfNote note, MoonPdfHighlightEntity row) {
        placeOrLeaveOut(note).ifPresent(place -> make(note, place, row));
    }

    private Optional<Place> placeOrLeaveOut(MoonPdfNote note) {
        Optional<Place> place = place(note);
        if (place.isEmpty()) {
            leaveOut(note, MoonHighlightProblem.OTHER_TEXT);
        } else if (place.get().boxes().isEmpty()) {
            leaveOut(note, MoonHighlightProblem.NO_PLACE);
        }
        return place.filter(found -> !found.boxes().isEmpty());
    }

    private void make(MoonPdfNote note, Place place, MoonPdfHighlightEntity row) {
        MoonHighlightContent theirs = inMoon(note);
        // The same each time, so that one whose row couldn't be saved isn't made twice.
        String id = UUID.nameUUIDFromBytes(("moon-" + source.matchId() + "-" + note.page() + "-" + note.start() + "-" + textHash(note.text()) + "-" + note.time()).getBytes(StandardCharsets.UTF_8)).toString();
        created.add(PdfReaderHighlight.make(mapper, id, note.page(), place.boxes(), theirs, place.page().text().text(place.range()), Instant.ofEpochMilli(note.time())));
        remember(row, note, id, theirs);
    }

    /** It was on both sides before they were synced. */
    private void pair(MoonPdfNote note, PdfReaderHighlight ours) {
        MoonHighlightContent theirs = inMoon(note);
        mapped.add(ours.id());
        MoonPdfHighlightEntity row = Optional.ofNullable(notInFile.get(ours.id())).orElseGet(MoonPdfHighlightEntity::new);
        lookFirstAtPhone(note, row);
        remember(row, note, ours.id(), theirs);
        MoonHighlightContent wanted = isLater(note, ours) ? theirs.orNoteOf(ours.content()) : ours.content().orNoteOf(theirs);
        if (wanted.equals(ours.content())) {
            paired++;
        } else {
            updated.add(ours.with(wanted, Instant.ofEpochMilli(note.time())));
            replaced++;
        }
    }

    private void lookFirstAtPhone(MoonPdfNote note, MoonPdfHighlightEntity row) {
        // Else the row says what the download had of it.
        if (isInPdf(note) || row.getPhoneLook() == null) {
            MoonHighlightContent theirs = inMoon(note);
            row.setOnPhone(theirs.lookHash(), theirs.noteHash());
            row.setPhoneGone(!isInPdf(note));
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
        row.setUnconfirmed(false);
        row.setMoonTime(note.time());
        if (!toSave.contains(row)) {
            toSave.add(row);
        }
    }

    private void leaveOut(MoonPdfNote note, MoonHighlightProblem problem) {
        leftOut.add(note.text().strip().replaceAll("\\s+", " "), problem);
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
        return MoonHighlightKey.hash(PdfPageText.lettersOf(text).replace("-", ""));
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

    /** Those of {@link #deleted}, in the same order. They are among {@link #toForget}, too. */
    List<MoonPdfHighlightEntity> deletedThere() {
        return deletedThere;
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
        return new MoonHighlightChanges(created.size(), changed, replaced, deleted.size(), kept, paired, leftOut.count(), leftOut.examples());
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

    /** Whether the PDF on the phone has one of Grimmory's highlights as it is here. */
    static boolean isOnPhone(@Nullable MoonPdfHighlightEntity known, PdfReaderHighlight ours) {
        return known != null && !isOutdatedOnPhone(known, ours);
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
