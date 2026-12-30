package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSentHighlight;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.FoundInMoon;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Moon+'s highlight file with Grimmory's new and changed highlights in it, and without those that were deleted here. Only works it out, after
 * {@link MoonHighlightPlan} has settled which are the same.
 *
 * <p>Moon+ merges the file into what it has when it opens the book or comes back to it ({@code BookDb.importNotesFromText}). It goes by
 * where a note starts, and by nothing else: whatever it has at that character is replaced, bookmarks as well, and a record of a deleted
 * note deletes what is there. So no two notes may start at one, and no such record may be left where a highlight is written. What the file only lacks
 * stays on the phone: to delete a highlight there takes such a record.
 */
final class MoonHighlightSending {

    /**
     * One that Moon+'s file has as Grimmory does now.
     *
     * @param known what was known of it; null for nothing
     * @param sent  what the phone hasn't seen of it yet
     */
    record Sent(MoonHighlightKey key, MoonHighlightPart look, MoonHighlightPart note, long annotationId, @Nullable MoonHighlightEntity known, MoonSentHighlight sent) {
    }

    /** What every record says of the book. Moon+ doesn't read it: its import takes the book that is open ({@code BookDb.importNotesFromText}). */
    record BookOnPhone(String title, String path, String lowerPath) {

        /** All that is known of a book without a record of the phone's. */
        static BookOnPhone named(String moonFileName) {
            return new BookOnPhone(moonFileName, moonFileName, moonFileName.toLowerCase(Locale.ROOT));
        }

        private static BookOnPhone of(MoonAnnotationRecord record) {
            return new BookOnPhone(record.filename(), record.path(), record.lowerPath());
        }
    }

    private final MoonAnnotationFile file;
    private final BookOnPhone bookOnPhone;
    private final List<MoonAnnotationRecord> records;
    private final Supplier<MoonCfiConverter> book;
    /** Made when it is needed first, as that reads the book. */
    private @Nullable MoonHighlightFinder finder;

    private final List<Sent> sent = new ArrayList<>();
    private final List<MoonDeletedHighlightEntity> deleted = new ArrayList<>();
    private final LeftOutHighlights leftOut = new LeftOutHighlights();
    /** Of the highlights that both sides had once: one that is gone from Moon+ keeps its place there. */
    private final Set<MoonHighlightKey> knownKeys;
    private final Set<Long> changedThere;
    private int added;
    private int replaced;
    private boolean exact = true;
    private boolean cleared;

    private MoonHighlightSending(MoonAnnotationFile file, BookOnPhone bookOnPhone, List<MoonHighlightEntity> known, Set<Long> changedThere, Supplier<MoonCfiConverter> book) {
        this.file = file;
        this.bookOnPhone = bookOnPhone;
        this.knownKeys = known.stream().map(MoonHighlightKey::of).collect(Collectors.toSet());
        this.changedThere = changedThere;
        this.records = new ArrayList<>(file.records().stream().filter(record -> !stopsImport(record)).toList());
        this.book = book;
    }

    /**
     * What the phone calls the book, by the records in a file of Moon+'s. A bookmark has another title than a highlight. When the last one was deleted
     * here, Grimmory's record of that has it. Empty for a file of Moon+'s that only has deleted notes, which has no header either and so can't be
     * imported by Moon+.
     */
    static Optional<BookOnPhone> bookIn(MoonAnnotationFile file) {
        List<MoonAnnotationRecord> live = file.records().stream().filter(record -> !record.isDeleted()).toList();
        return file.header().flatMap(_ -> live.stream().filter(MoonAnnotationRecord::isHighlight).findFirst().or(() -> live.stream().findFirst())
                .or(() -> file.records().stream().filter(MoonAnnotationRecord::isDeletedByGrimmory).findFirst())).map(BookOnPhone::of);
    }

    /**
     * What Grimmory has of a book's highlights.
     *
     * @param known        of those that both sides have
     * @param annotations  all of them, with every one that is {@code known}
     * @param toDelete     what was deleted here and is still in Moon+'s file
     * @param unclear      the IDs of those that Moon+ may have already
     * @param changedThere the IDs of those that were changed in Moon+, too, but before; empty when that is in the history already
     */
    record Ours(List<MoonHighlightEntity> known, List<Annotation> annotations, List<MoonDeletedHighlightEntity> toDelete, Set<Long> unclear, Set<Long> changedThere) {
    }

    /**
     * @param file        Moon+'s, or a new one
     * @param bookOnPhone for the new records, by {@link #bookIn} if the file says it
     * @param book        only read when there is a highlight that Moon+ doesn't have yet
     * @throws RuntimeException when the book can't be read
     */
    static MoonHighlightSending of(MoonAnnotationFile file, BookOnPhone bookOnPhone, Ours ours, Supplier<MoonCfiConverter> book) {
        MoonHighlightSending sending = new MoonHighlightSending(file, bookOnPhone, ours.known(), ours.changedThere(), book);
        // First, so that one that was made anew at the same place can take it.
        Set<MoonHighlightKey> keysToDelete = ours.toDelete().stream().map(MoonHighlightKey::of).collect(Collectors.toSet());
        ours.toDelete().forEach(highlight -> sending.delete(highlight, keysToDelete));
        Map<Long, MoonHighlightEntity> byAnnotation = ours.known().stream().collect(Collectors.toMap(MoonHighlightEntity::getAnnotationId, Function.identity()));
        ours.annotations().stream().sorted(Comparator.comparing(Annotation::getId))
                .forEach(annotation -> sending.send(annotation, byAnnotation.get(annotation.getId()), ours.unclear().contains(annotation.getId())));
        sending.clearPlacesOfLiveNotes();
        return sending;
    }

    /** The highlights that only wait for Moon+ to make its file. */
    static long countWaiting(List<MoonHighlightEntity> known, List<Annotation> annotations) {
        Set<Long> inMoon = known.stream().filter(one -> one.getSent() != MoonSentHighlight.NEW).map(MoonHighlightEntity::getAnnotationId).collect(Collectors.toSet());
        return annotations.stream().filter(annotation -> !inMoon.contains(annotation.getId())).count();
    }

    List<Sent> sent() {
        return sent;
    }

    /** Those that were deleted here, and that Moon+'s file has as deleted now, too. */
    List<MoonDeletedHighlightEntity> deleted() {
        return deleted;
    }

    /** Whether anything is new, changed or deleted in Moon+. */
    boolean hasNews() {
        return !sent.isEmpty() || !deleted.isEmpty();
    }

    /** Whether there is anything to write, if only so that Moon+ doesn't lose what it has. */
    boolean isToBeWritten() {
        return hasNews() || cleared;
    }

    MoonAnnotationFile toWrite() {
        return file.withRecords(records);
    }

    /** @param kept how many stay in Moon+ as they are, because they were changed there later */
    MoonHighlightChanges changes(int kept) {
        return new MoonHighlightChanges(added, sent.size() - added - replaced, replaced, deleted.size(), kept, 0, leftOut.count(), leftOut.examples());
    }

    /** Whether the place of every highlight that is new in Moon+ is certain. */
    boolean isExact() {
        return exact;
    }

    /** Whether a note that starts at the same character in Moon+ kept one from being sent. */
    boolean isBlocked() {
        return leftOut.has(MoonHighlightProblem.OCCUPIED);
    }

    private void send(Annotation annotation, @Nullable MoonHighlightEntity known, boolean unclear) {
        MoonAnnotationRecord there = known == null ? null : recordOf(MoonHighlightKey.of(known)).orElse(null);
        if (there != null) {
            change(there, annotation, known);
        } else if (known == null && unclear) {
            leftOut.add(annotation.getText(), MoonHighlightProblem.AMBIGUOUS);
        } else if (known == null) {
            add(annotation, null);
        } else if (known.getSent() == MoonSentHighlight.NEW) {
            // The phone uploaded all of its own without having seen this one, or lost it.
            add(annotation, known);
        }
    }

    /** Of several that are the same, the one changed last, as in {@link MoonHighlightPlan}. */
    private Optional<MoonAnnotationRecord> recordOf(MoonHighlightKey key) {
        return records.stream().filter(record -> record.isHighlight() && record.length() > 0 && MoonHighlightKey.of(record).equals(key))
                .max(Comparator.comparingLong(MoonAnnotationRecord::time));
    }

    // ---- Deleted ones ----

    /** Not where the phone has something else, too, which would go with it. */
    private void delete(MoonDeletedHighlightEntity highlight, Set<MoonHighlightKey> keysToDelete) {
        MoonAnnotationRecord there = recordOf(MoonHighlightKey.of(highlight)).orElse(null);
        if (there == null) {
            // It went with another one at the same place.
            deleted.add(highlight);
            return;
        }
        boolean isShared = records.stream().anyMatch(other -> other.isAtSamePlaceAs(there) && !other.isRemains()
                && !(other.isHighlight() && keysToDelete.contains(MoonHighlightKey.of(other))));
        if (isShared) {
            leftOut.add(highlight.getText(), MoonHighlightProblem.OCCUPIED);
            return;
        }
        records.removeIf(there::isAtSamePlaceAs);
        records.add(there.asDeleted());
        deleted.add(highlight);
    }

    // ---- Changed ones ----

    /** Only what has no news from Moon+: that stays, for when Grimmory may take it over. */
    private void change(MoonAnnotationRecord there, Annotation annotation, MoonHighlightEntity known) {
        MoonHighlightContent ours = MoonHighlightContent.inGrimmory(annotation);
        MoonHighlightContent theirs = MoonHighlightContent.inMoon(there);
        MoonHighlightPart look = MoonHighlightPart.look(known, theirs, ours);
        MoonHighlightPart note = MoonHighlightPart.note(known, theirs, ours);
        MoonHighlightContent wanted = (look.isNews() ? theirs : ours).withNote(note.isNews() ? theirs.note() : ours.note());
        if (wanted.equals(theirs)) {
            return;
        }
        if (isOccupied(there)) {
            leftOut.add(annotation.getText(), MoonHighlightProblem.OCCUPIED);
            return;
        }
        long time = Math.max(there.time(), changedAt(annotation));
        records.set(records.indexOf(there), wanted.putInto(there).withTime(time));
        clearPlaceOf(there);
        sent.add(new Sent(MoonHighlightKey.of(there), look.onceSent(time), note.onceSent(time), annotation.getId(), known,
                known.getSent() == null ? MoonSentHighlight.CHANGED : known.getSent()));
        replaced += changedThere.contains(annotation.getId()) ? 1 : 0;
    }

    // ---- New ones ----

    private void add(Annotation annotation, @Nullable MoonHighlightEntity known) {
        if (finder == null) {
            finder = new MoonHighlightFinder(book.get());
        }
        FoundInMoon found = finder.findInMoon(annotation.getCfi(), annotation.getText());
        MoonPassage passage = found.passage();
        if (passage == null) {
            leftOut.add(annotation.getText(), found.failure());
            return;
        }
        MoonHighlightContent content = MoonHighlightContent.inGrimmory(annotation);
        MoonAnnotationRecord record = content.putInto(new MoonAnnotationRecord(nextId(), bookOnPhone.title(), bookOnPhone.path(), bookOnPhone.lowerPath(),
                passage.chapter(), passage.split(), passage.offset(), passage.text().length(), MoonHighlightContent.HIGHLIGHT_OPACITY, timeOf(annotation, known),
                "", "", "", "0", "0", "0").withHighlightedText(passage.text()));
        if (isOccupied(record)) {
            leftOut.add(annotation.getText(), MoonHighlightProblem.OCCUPIED);
            return;
        }
        MoonHighlightKey key = MoonHighlightKey.of(record);
        if (known == null && knownKeys.contains(key)) {
            leftOut.add(annotation.getText(), MoonHighlightProblem.AMBIGUOUS);
            return;
        }
        clearPlaceOf(record);
        records.add(record);
        sent.add(new Sent(key, MoonHighlightPart.ofNew(content.lookHash(), record.time()), MoonHighlightPart.ofNew(content.noteHash(), record.time()),
                annotation.getId(), known, MoonSentHighlight.NEW));
        exact &= passage.exact();
        added++;
    }

    /** Moon+ gives them new numbers, and so only needs one that isn't there yet. */
    private String nextId() {
        return String.valueOf(1 + records.stream().map(MoonAnnotationRecord::id).filter(id -> id.matches("\\d{1,18}")).mapToLong(Long::parseLong).max().orElse(0));
    }

    // ---- What else is there ----

    /** By a note that the phone has. */
    private boolean isOccupied(MoonAnnotationRecord highlight) {
        return records.stream().anyMatch(other -> other != highlight && other.isAtSamePlaceAs(highlight) && !other.isRemains());
    }

    /** What is left of deleted notes would delete the highlight, or replace it. */
    private void clearPlaceOf(MoonAnnotationRecord highlight) {
        records.removeIf(other -> other.isAtSamePlaceAs(highlight) && other.isRemains());
    }

    /**
     * When someone deletes a note on the phone and makes another one at the same place, Moon+'s file has both the new one and the record of the old
     * one. The next time that the book is opened, that would delete the new one on the phone. A record of the live one's own deletion stays, so that it goes.
     */
    private void clearPlacesOfLiveNotes() {
        for (MoonAnnotationRecord live : List.copyOf(records)) {
            boolean isBookmark = live.kind() == MoonAnnotationRecord.Kind.BOOKMARK;
            if (!live.isRemains() && records.stream().anyMatch(other -> other.isAtSamePlaceAs(live) && !other.isDeletionOf(live)
                    && (isBookmark ? other.isDeleted() : other.isDeletedHighlight()))) {
                clearPlaceOf(live);
                cleared = true;
            }
        }
    }

    /**
     * Makes a file of Moon+'s that only has deleted notes one that it imports. With the first header, it would take its own record of a deleted note of two lines for a
     * note without a length ({@code BookDb.importNotesFromText}). The phone has deleted that one already, so it needs no such record.
     */
    static MoonAnnotationFile withFirstHeader(MoonAnnotationFile file, MoonAnnotationHeader header) {
        return file.withHeader(header).withRecords(file.records().stream().filter(record -> !record.isDeleted() || record.note().indexOf('\n') < 0).toList());
    }

    /**
     * Moon+ doesn't escape the line breaks of a deleted note. From three lines on it finds one of them where a number should be, and then
     * takes nothing more from the file, nor shows what it took. So such a record is of no use, and would keep highlights from the phone.
     */
    private static boolean stopsImport(MoonAnnotationRecord record) {
        return record.isDeleted() && record.note().chars().filter(sign -> sign == '\n').count() > 1;
    }

    /**
     * What Moon+ is to take for the time of a highlight that it gets. Later than that of anything that was at its place when the phone last had it, so that a record of
     * that isn't taken for one of this.
     */
    static long timeOf(Annotation annotation, @Nullable MoonHighlightEntity known) {
        return known == null || known.getAtRiskTime() == null ? changedAt(annotation) : Math.max(changedAt(annotation), known.getAtRiskTime());
    }

    private static long changedAt(Annotation annotation) {
        return changeTime(annotation).toEpochMilli();
    }

    /** The database keeps it in seconds. */
    static Instant changeTime(Annotation annotation) {
        return annotation.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant();
    }
}
