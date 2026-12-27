package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSentHighlight;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.FoundInMoon;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Moon+'s highlight file with Grimmory's new and changed highlights in it. Only works it out, after {@link MoonHighlightPlan} has
 * settled which are the same.
 *
 * <p>Moon+ merges the file into what it has when it opens the book or comes back to it ({@code BookDb.importNotesFromText}). It goes by
 * where a note starts, and by nothing else: whatever it has at that character is replaced, bookmarks as well, and a record of a deleted
 * note deletes what is there. So no two notes may start at one, and no such record may be left where a highlight is written.
 */
final class MoonHighlightSending {

    /**
     * One that Moon+'s file has as Grimmory does now.
     *
     * @param lookHash as in {@link MoonHighlightEntity#getLookHash}, and so on
     * @param known    what was known of it; null for nothing
     */
    record Sent(MoonHighlightKey key, String lookHash, String noteHash, long annotationId, @Nullable MoonHighlightEntity known, Unseen unseen) {
    }

    /**
     * What the phone hasn't seen of a highlight yet, as in {@link MoonHighlightEntity#getSent}, and so on.
     */
    record Unseen(@Nullable MoonSentHighlight sent, @Nullable Long replacedTime, @Nullable String replacedLooks, @Nullable String replacedNotes) {

        static final Unseen NOTHING = new Unseen(null, null, null, null);
        static final Unseen ALL = new Unseen(MoonSentHighlight.NEW, null, null, null);

        void putInto(MoonHighlightEntity known) {
            known.setSent(sent);
            known.setReplacedTime(replacedTime);
            known.setReplacedLooks(replacedLooks);
            known.setReplacedNotes(replacedNotes);
        }
    }

    private final MoonAnnotationFile file;
    private final MoonAnnotationRecord template;
    private final List<MoonAnnotationRecord> records;
    private final Supplier<MoonCfiConverter> book;
    /** Made when it is needed first, as that reads the book. */
    private @Nullable MoonHighlightFinder finder;

    private final List<Sent> sent = new ArrayList<>();
    private final List<MoonHighlightEntity> deletedThere = new ArrayList<>();
    private final LeftOutHighlights leftOut = new LeftOutHighlights();
    private final Set<Long> changedThere;
    private int added;
    private int replaced;
    private boolean exact = true;

    private MoonHighlightSending(MoonAnnotationFile file, Set<Long> changedThere, Supplier<MoonCfiConverter> book) {
        this.file = file;
        this.changedThere = changedThere;
        this.records = new ArrayList<>(file.records());
        this.book = book;
        this.template = template(file).orElseThrow();
    }

    /**
     * What every record says of the book, which only the phone knows. A bookmark has another title than a highlight. Empty for a file
     * that only has deleted notes, which has no header either and so can't be imported by Moon+.
     */
    private static Optional<MoonAnnotationRecord> template(MoonAnnotationFile file) {
        List<MoonAnnotationRecord> live = file.records().stream().filter(record -> !record.isDeleted()).toList();
        return file.header().flatMap(_ -> live.stream().filter(MoonAnnotationRecord::isHighlight).findFirst().or(() -> live.stream().findFirst()));
    }

    /**
     * @param file         Moon+'s, with at least one note that isn't deleted: see {@link #canTake}
     * @param known        of the highlights that both sides have
     * @param annotations  Grimmory's of the book, with every one that is {@code known}
     * @param unclear      the IDs of those that Moon+ may have already
     * @param changedThere the IDs of those that were changed in Moon+, too, but before; empty when that is in the history already
     * @param book         only read when there is a highlight that Moon+ doesn't have yet
     * @throws RuntimeException when the book can't be read
     */
    static MoonHighlightSending of(MoonAnnotationFile file, List<MoonHighlightEntity> known, List<Annotation> annotations, Set<Long> unclear,
                                   Set<Long> changedThere, Supplier<MoonCfiConverter> book) {
        MoonHighlightSending sending = new MoonHighlightSending(file, changedThere, book);
        Map<Long, MoonHighlightEntity> byAnnotation = known.stream().collect(Collectors.toMap(MoonHighlightEntity::getAnnotationId, Function.identity()));
        annotations.stream().sorted(Comparator.comparing(Annotation::getId))
                .forEach(annotation -> sending.send(annotation, byAnnotation.get(annotation.getId()), unclear.contains(annotation.getId())));
        return sending;
    }

    /** Whether highlights can be added to a file of Moon+'s. */
    static boolean canTake(MoonAnnotationFile file) {
        return template(file).isPresent();
    }

    /** The highlights that only wait for Moon+ to make its file. */
    static long countWaiting(List<MoonHighlightEntity> known, List<Annotation> annotations) {
        Set<Long> inMoon = known.stream().filter(one -> one.getSent() != MoonSentHighlight.NEW).map(MoonHighlightEntity::getAnnotationId).collect(Collectors.toSet());
        return annotations.stream().filter(annotation -> !inMoon.contains(annotation.getId())).count();
    }

    List<Sent> sent() {
        return sent;
    }

    /** Those that were deleted on the phone before a file of Moon+'s had them. */
    List<MoonHighlightEntity> deletedThere() {
        return deletedThere;
    }

    MoonAnnotationFile toWrite() {
        return file.withRecords(records);
    }

    /** @param kept how many stay in Moon+ as they are, because they were changed there later */
    MoonHighlightChanges changes(int kept) {
        return new MoonHighlightChanges(added, sent.size() - added - replaced, replaced, kept, 0, leftOut.count(), leftOut.examples());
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
            // The phone uploaded all of its own without having seen this one, unless someone deleted it there.
            if (records.stream().anyMatch(record -> record.isDeleted() && isOf(record, known, annotation))) {
                deletedThere.add(known);
            } else {
                add(annotation, known);
            }
        }
    }

    /** Of several that are the same, the one changed last, as in {@link MoonHighlightPlan}. */
    private Optional<MoonAnnotationRecord> recordOf(MoonHighlightKey key) {
        return records.stream().filter(record -> record.isHighlight() && record.length() > 0 && MoonHighlightKey.of(record).equals(key))
                .max(Comparator.comparingLong(MoonAnnotationRecord::time));
    }

    /** Moon+'s record of a deleted note only has its place and its time. An older one is of a note that was there before. */
    private static boolean isOf(MoonAnnotationRecord deleted, MoonHighlightEntity known, Annotation annotation) {
        return deleted.chapter() == known.getChapter() && deleted.split() == known.getSplit() && deleted.offset() == known.getPosition()
                && deleted.time() >= changedAt(annotation);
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
        records.set(records.indexOf(there), wanted.putInto(there).withTime(Math.max(there.time(), changedAt(annotation))));
        clearPlaceOf(there);
        boolean isFirst = known.getSent() == null;
        sent.add(new Sent(MoonHighlightKey.of(there), look.isNews() ? look.last() : look.ours(), note.isNews() ? note.last() : note.ours(), annotation.getId(), known,
                new Unseen(isFirst ? MoonSentHighlight.CHANGED : known.getSent(), isFirst ? Long.valueOf(there.time()) : known.getReplacedTime(),
                        look.isNews() ? look.replacedSoFar() : look.replacedOnceSent(), note.isNews() ? note.replacedSoFar() : note.replacedOnceSent())));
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
        MoonAnnotationRecord record = content.putInto(new MoonAnnotationRecord(nextId(), template.filename(), template.path(), template.lowerPath(),
                passage.chapter(), passage.split(), passage.offset(), passage.text().length(), MoonHighlightContent.HIGHLIGHT_OPACITY, changedAt(annotation),
                "", "", "", "0", "0", "0").withHighlightedText(passage.text()));
        if (isOccupied(record)) {
            leftOut.add(annotation.getText(), MoonHighlightProblem.OCCUPIED);
            return;
        }
        clearPlaceOf(record);
        records.add(record);
        sent.add(new Sent(MoonHighlightKey.of(record), content.lookHash(), content.noteHash(), annotation.getId(), known, Unseen.ALL));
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
        return records.stream().anyMatch(other -> other != highlight && other.isAtSamePlaceAs(highlight) && !isRemains(other));
    }

    /** What is left of deleted notes would delete the highlight, or replace it. */
    private void clearPlaceOf(MoonAnnotationRecord highlight) {
        records.removeIf(other -> other.isAtSamePlaceAs(highlight) && isRemains(other));
    }

    /**
     * Moon+'s record of a deleted note, or a highlight without a length: that is what Moon+ makes of such a record when the note had two
     * lines ({@code BookDb.deletedNotesToText}).
     */
    private static boolean isRemains(MoonAnnotationRecord record) {
        return record.isDeleted() || record.isHighlight() && record.length() == 0;
    }

    private static long changedAt(Annotation annotation) {
        return changeTime(annotation).toEpochMilli();
    }

    /** The database keeps it in seconds. */
    static Instant changeTime(Annotation annotation) {
        return annotation.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant();
    }
}
