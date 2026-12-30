package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSentHighlight;
import org.booklore.service.moonsync.position.epub.HighlightText;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderSelection;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Found;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What is to be done to bring Moon+'s highlights in a book to Grimmory. Only works it out, from both sides as they are now and
 * what is known of the last time.
 *
 * <p>A highlight that is new in Moon+ can be in Grimmory already: made there by hand, or by readsync. Then the two are recognized
 * by their place and text, and none is made.
 *
 * <p>Comes before {@link MoonHighlightSending}, also when nothing may come to Grimmory: what is the same highlight, and whose change
 * counts, has to be settled before any is sent. What isn't Moon+'s last known content after this plan is Moon+'s news, and stays.
 */
final class MoonHighlightPlan {

    /** As long as Grimmory's columns. */
    private static final int LONGEST_TEXT = 5000;
    private static final int LONGEST_CFI = 1000;
    private static final int LONGEST_TITLE = 500;
    /** Characters, for a text of more than 10. Moon+ takes fewer for a shorter one. */
    private static final int MERGED_WITHIN = 50;

    /**
     * About the file of Moon+'s that the highlights are from.
     *
     * @param takesOver whether anything may be made or changed in Grimmory
     * @param deletes   whether anything may be deleted in Grimmory
     * @param hasNews   whether Moon+'s file can have highlights that weren't brought over yet; those it had before were deleted here, and so were
     *                  others in a file that has no notes of Moon+'s, unless the book file is in another book since
     * @param writer    who wrote the file last
     * @param savedAt   when the file was written
     * @param before    where the notes were in the file that was looked at last; null when that isn't known
     */
    record Source(boolean takesOver, boolean deletes, boolean hasNews, Writer writer, Instant savedAt, @Nullable Set<MoonNotePlace> before) {

        enum Writer {
            /** There is no file. */
            NOBODY,
            /** The file shows what the phone has. */
            MOON,
            /** Grimmory wrote to a file that has Moon+'s notes, too. What of that the phone has isn't known. */
            GRIMMORY_OVER_MOON,
            /** Grimmory made the file, or took it over from Moon+ when it only had deleted notes. Nothing in it shows what the phone has. */
            GRIMMORY_ALONE,
            /** The same, and everything in it was sent from this book, or came to it: what isn't here any more was deleted here, also when nobody noted that. */
            GRIMMORY_FROM_THIS_BOOK;

            boolean hasOnlyOurNotes() {
                return this == GRIMMORY_ALONE || this == GRIMMORY_FROM_THIS_BOOK;
            }

            boolean isGrimmory() {
                return this != NOBODY && this != MOON;
            }
        }

        /** For a book that Moon+ has no highlight file of. */
        static Source ofNoFile() {
            return new Source(false, false, false, Writer.NOBODY, Instant.now(), null);
        }

        boolean bringsNew() {
            return takesOver && hasNews;
        }

        boolean isLastWrittenHere() {
            return writer.isGrimmory();
        }

        boolean showsDeletions() {
            return writer == Writer.GRIMMORY_FROM_THIS_BOOK;
        }
    }

    /**
     * One highlight that is the same on both sides from now on.
     *
     * @param lookHash   of the colour and style that are settled: Moon+'s, or Grimmory's if Moon+'s are news that may not come here
     * @param noteHash   the same of the note
     * @param known      what was known of it, or of the one in Grimmory; null for nothing
     * @param annotation the ID of the one in Grimmory, or null for one that is to be made
     * @param toMake     null when there is one
     * @param toChange   what the one in Grimmory is to have, or null when it stays as it is
     */
    record Step(MoonHighlightKey key, String lookHash, String noteHash, @Nullable MoonHighlightEntity known, @Nullable Long annotation,
                @Nullable CreateAnnotationRequest toMake, @Nullable MoonHighlightContent toChange) {
    }

    /**
     * One that Grimmory had sent, and that was deleted here without anyone noting it.
     *
     * @param highlight as it was, by the file. Whose it was isn't known here
     */
    record Unnoted(MoonHighlightKey key, Annotation highlight) {
    }

    /** A highlight of Moon+'s that nothing is known of, and its place in Grimmory. */
    private record Placed(MoonHighlightKey key, MoonAnnotationRecord highlight, ReaderSelection place) {
    }

    private final long bookId;
    private final List<MoonAnnotationRecord> records;
    private final List<Annotation> annotations;
    private final Supplier<MoonCfiConverter> book;
    private final Map<MoonHighlightKey, MoonAnnotationRecord> inMoon;
    private final Map<Long, MoonHighlightEntity> knownByAnnotation;
    private final Map<MoonHighlightKey, MoonDeletedHighlightEntity> deletedHere;
    private final Source source;

    private final List<Step> steps = new ArrayList<>();
    private final List<MoonHighlightEntity> confirmed = new ArrayList<>();
    private final List<MoonHighlightEntity> deletedThere = new ArrayList<>();
    private final List<MoonHighlightEntity> lostThere = new ArrayList<>();
    private final List<MoonDeletedHighlightEntity> stillThere = new ArrayList<>();
    private final List<MoonDeletedHighlightEntity> goneThere = new ArrayList<>();
    private final List<MoonDeletedHighlightEntity> sentAsDeleted = new ArrayList<>();
    private final List<Unnoted> deletedUnnoted = new ArrayList<>();
    private final Set<Long> unclear = new HashSet<>();
    private final Set<Long> kept = new HashSet<>();
    private final LeftOutHighlights leftOut = new LeftOutHighlights();
    private int added;
    private int changed;
    private int replaced;
    private int paired;
    private boolean exact = true;

    private MoonHighlightPlan(long bookId, List<MoonAnnotationRecord> records, List<MoonHighlightEntity> known, List<MoonDeletedHighlightEntity> deletedHere,
                              List<Annotation> annotations, Supplier<MoonCfiConverter> book, Source source) {
        this.source = source;
        this.bookId = bookId;
        this.records = records;
        this.annotations = annotations;
        this.book = book;
        this.inMoon = highlightsOf(records);
        this.knownByAnnotation = known.stream().collect(Collectors.toMap(MoonHighlightEntity::getAnnotationId, Function.identity()));
        this.deletedHere = deletedHere.stream().collect(Collectors.toMap(MoonHighlightKey::of, Function.identity(), (_, last) -> last));
    }

    /**
     * @param records     of Moon+'s file: its bookmarks are left alone
     * @param known       of the last time
     * @param deletedHere what was deleted in Grimmory, and the phone may still have
     * @param annotations Grimmory's of the book, with every one that is {@code known}
     * @param book        only read when there is a highlight that isn't known yet
     * @throws RuntimeException when the book can't be read
     */
    static MoonHighlightPlan of(long bookId, List<MoonAnnotationRecord> records, List<MoonHighlightEntity> known, List<MoonDeletedHighlightEntity> deletedHere,
                                List<Annotation> annotations, Supplier<MoonCfiConverter> book, Source source) {
        MoonHighlightPlan plan = new MoonHighlightPlan(bookId, records, known, deletedHere, annotations, book, source);
        plan.work(known);
        return plan;
    }

    List<Step> steps() {
        return steps;
    }

    /**
     * Those of which nothing has to be done, but something else is known now: that Moon+'s own file has them as Grimmory sent them, that the phone may lose
     * them or won't any more, or that someone deleted them there while nothing is deleted here.
     */
    List<MoonHighlightEntity> confirmed() {
        return confirmed;
    }

    /** Those that were deleted in Moon+, and so are to be deleted here. */
    List<MoonHighlightEntity> deletedThere() {
        return deletedThere;
    }

    /** Those that are gone from Moon+'s file, but stay here. Moon+ is to get them again. */
    List<MoonHighlightEntity> lostThere() {
        return lostThere;
    }

    /**
     * Set when Moon+ is about to lose one of its highlights without anyone deleting it, and without a word: its file has something else at the same place, the
     * record of another highlight that was deleted, or another note. When the book is opened again, the import then deletes both
     * ({@code BookDb.importNotesFromText}). With the record of its own deletion it goes, too, but that is what someone wanted.
     *
     * @return the time from which on Moon+'s record of a deleted highlight at that place is of this one, and not of another one; null when it isn't at risk
     */
    @Nullable Long atRiskTime(MoonHighlightKey key) {
        MoonAnnotationRecord highlight = inMoon.get(key);
        if (highlight == null || source.isLastWrittenHere()) {
            return null;
        }
        List<MoonAnnotationRecord> others = records.stream().filter(record -> MoonNotePlace.of(record).equals(MoonNotePlace.of(key)))
                .filter(record -> record.isDeleted() ? record.isDeletedHighlight() && !record.isDeletionOf(highlight) : !(record.isHighlight() && MoonHighlightKey.of(record).equals(key))).toList();
        if (others.isEmpty()) {
            return null;
        }
        // Not the time that the file has for this one: in the record of a highlight that was made or changed since the book was opened, Moon+ has
        // an earlier one, from before it was stored (A.removeNote, BookDb.insertNote).
        return others.stream().filter(other -> other.kind() != MoonAnnotationRecord.Kind.BOOKMARK).mapToLong(other -> other.time() + 1).max().orElse(0);
    }

    /** Those that were deleted here, and are still in Moon+'s file. */
    List<MoonDeletedHighlightEntity> stillThere() {
        return stillThere;
    }

    /** Those that were deleted here, and that the phone doesn't have any more either. */
    List<MoonDeletedHighlightEntity> goneThere() {
        return goneThere;
    }

    /** Those that were deleted here, and that the file has as deleted because Grimmory wrote it so. The phone may still have them. */
    List<MoonDeletedHighlightEntity> sentAsDeleted() {
        return sentAsDeleted;
    }

    /**
     * Those that were deleted here without anyone noting it: Google's answer to sending them had got lost, Moon+ sync was off, or the book was linked anew since. They
     * are to count as deleted in another plan.
     */
    List<Unnoted> deletedUnnoted() {
        return deletedUnnoted;
    }

    /** The IDs of Grimmory's highlights that can be one of Moon+'s or not. */
    Set<Long> unclear() {
        return unclear;
    }

    /** The IDs of those that Moon+ changed, too, but that stay as they are in Grimmory. */
    Set<Long> kept() {
        return kept;
    }

    MoonHighlightChanges changes() {
        return new MoonHighlightChanges(added, changed, replaced, deletedThere.size(), kept.size(), paired, leftOut.count(), leftOut.examples());
    }

    /** Whether the place of every highlight that is made is certain. */
    boolean isExact() {
        return exact;
    }

    /**
     * By key, in the order they were made in. Of two that are the same, the one changed last. A record without a length is none: Moon+
     * takes its own record of a deleted highlight for a new one when that had a note of two lines ({@code BookDb.deletedNotesToText}).
     */
    private static Map<MoonHighlightKey, MoonAnnotationRecord> highlightsOf(List<MoonAnnotationRecord> records) {
        Map<MoonHighlightKey, MoonAnnotationRecord> byKey = new LinkedHashMap<>();
        records.stream().filter(record -> record.isHighlight() && record.length() > 0 && !HighlightText.keyInMoon(record.text()).isEmpty())
                .sorted(Comparator.comparingLong(MoonAnnotationRecord::time)).forEach(record -> byKey.put(MoonHighlightKey.of(record), record));
        return byKey;
    }

    private void work(List<MoonHighlightEntity> known) {
        Map<Long, Annotation> byId = annotations.stream().collect(Collectors.toMap(Annotation::getId, Function.identity()));
        Map<MoonHighlightKey, MoonHighlightEntity> byKey = known.stream().collect(Collectors.toMap(MoonHighlightKey::of, Function.identity()));
        Map<MoonHighlightKey, MoonAnnotationRecord> unknown = new LinkedHashMap<>();
        inMoon.forEach((key, highlight) -> {
            MoonHighlightEntity before = byKey.get(key);
            if (before == null) {
                unknown.put(key, highlight);
            } else {
                update(key, highlight, before, byId.get(before.getAnnotationId()));
            }
        });
        boolean hasNew = (source.bringsNew() || source.showsDeletions()) && !unknown.values().stream().allMatch(this::isDeletedHere);
        if (!unknown.isEmpty() && (hasNew || !annotations.stream().allMatch(this::isInMoon))) {
            MoonHighlightFinder finder = new MoonHighlightFinder(book.get());
            match(finder, place(finder, unknown));
        }
        settleDeletedHere();
        settleMissing(known, byId);
    }

    /**
     * Moon+ gives a highlight the time of its last change ({@code BookDb.insertNote}). By a phone whose clock is ahead, that can be
     * later than the file.
     */
    private Instant changedAt(MoonAnnotationRecord highlight) {
        Instant changed = Instant.ofEpochMilli(highlight.time());
        return highlight.time() > 0 && changed.isBefore(source.savedAt()) ? changed : source.savedAt();
    }

    /** Whether a highlight was changed in Moon+ after one of Grimmory's was. The database keeps Grimmory's time in seconds. */
    private boolean isMoonNewer(MoonAnnotationRecord highlight, Annotation annotation) {
        return MoonHighlightSending.changeTime(annotation).isBefore(changedAt(highlight).truncatedTo(ChronoUnit.SECONDS));
    }

    // ---- Deleted here ----

    /** Unless someone changed it on the phone after that, or made it anew: then it comes back. */
    private boolean isDeletedHere(MoonAnnotationRecord highlight) {
        MoonDeletedHighlightEntity deleted = deletedHere.get(MoonHighlightKey.of(highlight));
        return deleted != null && !changedAt(highlight).isAfter(deleted.getDeletedAt());
    }

    /** Those that someone highlighted again here are settled already. */
    private void settleDeletedHere() {
        Set<MoonHighlightKey> settled = steps.stream().map(Step::key).collect(Collectors.toSet());
        deletedHere.forEach((key, deleted) -> {
            MoonAnnotationRecord highlight = inMoon.get(key);
            if (highlight == null) {
                boolean isOurRecord = records.stream().anyMatch(record -> record.isDeletedByGrimmory() && MoonNotePlace.of(record).equals(MoonNotePlace.of(key)));
                if (source.isLastWrittenHere() && isOurRecord) {
                    sentAsDeleted.add(deleted);
                } else if (!source.isLastWrittenHere() || deleted.getSyncedAt() == null) {
                    // In a file of Grimmory's, it is only missing without that when the phone had deleted it before.
                    goneThere.add(deleted);
                }
            } else if (!settled.contains(key) && isDeletedHere(highlight)) {
                stillThere.add(deleted);
            }
        });
    }

    // ---- Deleted in Moon+ ----

    /**
     * Moon+ writes a record of a deleted note, but only until the book is opened there again ({@code ActivityTxt.initExtras}), so mostly the
     * highlight is just missing. One that the phone never had, or can have lost by itself, is missing, too, and is only deleted if there is such a record.
     *
     * <p>What the phone lost has to be told from that at once, also when nothing is deleted here: its next files have what this one has.
     */
    private void settleMissing(List<MoonHighlightEntity> known, Map<Long, Annotation> byId) {
        Set<Long> settled = steps.stream().map(Step::annotation).collect(Collectors.toSet());
        List<MoonHighlightEntity> missing = known.stream()
                .filter(one -> !inMoon.containsKey(MoonHighlightKey.of(one)) && !settled.contains(one.getAnnotationId())).toList();
        boolean isComplete = isComplete(missing);
        for (MoonHighlightEntity one : missing) {
            Annotation annotation = byId.get(one.getAnnotationId());
            boolean isDeleted = isComplete && wasSurelyThere(one) && !isMerged(one) || records.stream().anyMatch(record -> isRecordOf(record, one, annotation));
            if (isDeleted && !source.deletes()) {
                // The next file needn't say so any more.
                confirmed.add(one);
            } else if (isDeleted && !isChangedHereSince(annotation, one)) {
                deletedThere.add(one);
            } else if (one.getSent() != MoonSentHighlight.NEW) {
                lostThere.add(one);
            }
        }
    }

    /** Whether the phone had it, and can't have lost it to something else at the same place. */
    private static boolean wasSurelyThere(MoonHighlightEntity known) {
        return known.getSent() != MoonSentHighlight.NEW && known.getAtRiskTime() == null;
    }

    /**
     * Whether Moon+ can have dropped it for another one of the same text within a few words, which it does without a word when it loads the highlights
     * ({@code BookDb.getNotesHighlights}): mostly the first of the two, but not if that has a note. They have the same colour then, but that can have
     * been changed on the phone just before.
     */
    private boolean isMerged(MoonHighlightEntity known) {
        return inMoon.keySet().stream().anyMatch(other -> other.chapter() == known.getChapter() && other.split() == known.getSplit()
                && other.textHash().equals(known.getTextHash()) && Math.abs(other.position() - known.getPosition()) < MERGED_WITHIN);
    }

    /**
     * Whether Moon+ says that a highlight was deleted there. Its record of a deleted note only has the place and the time of the note. An older one than
     * the highlight is of a note that was there before. That matters when Grimmory sent the highlight, and no file of Moon+'s own had it yet
     * ({@link MoonHighlightSending#timeOf}), and when something else was at its place.
     */
    private static boolean isRecordOf(MoonAnnotationRecord record, MoonHighlightEntity known, Annotation annotation) {
        if (!record.isDeletedHighlight() || !MoonNotePlace.of(record).equals(MoonNotePlace.of(known))) {
            return false;
        }
        if (known.getSent() == MoonSentHighlight.NEW) {
            return record.time() >= MoonHighlightSending.timeOf(annotation, known);
        }
        return known.getAtRiskTime() == null || record.time() >= known.getAtRiskTime();
    }

    /**
     * Whether the file has all of Moon+'s notes, so that what is missing was deleted. A phone that lost its notes, as when Moon+ was installed again,
     * and couldn't get them from Drive either, uploads only what was made there since. So the file has to have one of those that were there before,
     * if only as deleted, as when none is left. Unless there was only one.
     */
    private boolean isComplete(List<MoonHighlightEntity> missing) {
        Set<MoonNotePlace> there = records.stream().map(MoonNotePlace::of).collect(Collectors.toSet());
        Set<MoonNotePlace> before = new HashSet<>(source.before() != null ? source.before() : knownByAnnotation.values().stream().map(MoonNotePlace::of).toList());
        // The phone needn't ever have had them.
        missing.stream().filter(one -> one.getSent() == MoonSentHighlight.NEW).map(MoonNotePlace::of).forEach(before::remove);
        return before.size() <= 1 && !records.isEmpty() || before.stream().anyMatch(there::contains);
    }

    /** Then the newer of the two counts, as with two changes. Nobody knows when it was deleted, only that it was before the file was written. */
    private boolean isChangedHereSince(Annotation annotation, MoonHighlightEntity known) {
        MoonHighlightContent ours = MoonHighlightContent.inGrimmory(annotation);
        boolean isChanged = !ours.lookHash().equals(known.getLookHash()) || !ours.noteHash().equals(known.getNoteHash());
        return isChanged && MoonHighlightSending.changeTime(annotation).isAfter(source.savedAt());
    }

    // ---- Known ones ----

    /**
     * The note is one thing, and the colour with the style another: only what was changed in Moon+ is taken over, so a new colour
     * there leaves a note alone that only Grimmory has.
     */
    private void update(MoonHighlightKey key, MoonAnnotationRecord highlight, MoonHighlightEntity before, Annotation annotation) {
        MoonHighlightContent theirs = MoonHighlightContent.inMoon(highlight);
        MoonHighlightContent ours = MoonHighlightContent.inGrimmory(annotation);
        MoonHighlightPart look = MoonHighlightPart.look(before, theirs, ours);
        MoonHighlightPart note = MoonHighlightPart.note(before, theirs, ours);
        if (!look.isNews() && !note.isNews()) {
            if (!source.isLastWrittenHere() && (before.getSent() != null || !Objects.equals(before.getAtRiskTime(), atRiskTime(key)))) {
                confirmed.add(before);
            }
            return;
        }
        if (source.takesOver() && theirs.note().length() > LONGEST_TEXT) {
            leaveOut(highlight, MoonHighlightProblem.TOO_LONG);
            return;
        }
        boolean moonNewer = isMoonNewer(highlight, annotation);
        // A note isn't lost to none when that needn't mean that someone deleted it: they can have highlighted the same passage on the phone before
        // it got this one, or gone back to an old colour there before it got the note.
        boolean lacksNote = theirs.note().isEmpty() && (before.getSent() == MoonSentHighlight.NEW || look.isReplaced());
        boolean takesLook = look.isTheirs(note, highlight.time(), moonNewer);
        boolean takesNote = !lacksNote && note.isTheirs(look, highlight.time(), moonNewer);
        MoonHighlightContent wanted = (takesLook ? theirs : ours).withNote(takesNote ? theirs.note() : ours.note());
        if (takesLook && look.isConflicting() && look.isChangedHere() || takesNote && note.isConflicting() && note.isChangedHere()) {
            replaced++;
        } else if (!wanted.equals(ours)) {
            changed++;
        } else if (look.isConflicting() && !look.isOldCopy(note, highlight.time()) || note.isConflicting() && !lacksNote && !note.isOldCopy(look, highlight.time())) {
            kept.add(annotation.getId());
        }
        settle(key, theirs, ours, wanted, before, annotation);
    }

    /**
     * What isn't taken over, because nothing may come to Grimmory, stays news of Moon+'s, and wins as long as Grimmory's doesn't change
     * again.
     *
     * @param wanted what both are to have
     */
    private void settle(MoonHighlightKey key, MoonHighlightContent theirs, MoonHighlightContent ours, MoonHighlightContent wanted,
                        @Nullable MoonHighlightEntity known, Annotation annotation) {
        boolean isLookSettled = source.takesOver() || wanted.lookHash().equals(ours.lookHash());
        boolean isNoteSettled = source.takesOver() || wanted.note().equals(ours.note());
        steps.add(new Step(key, (isLookSettled ? theirs : ours).lookHash(), (isNoteSettled ? theirs : ours).noteHash(), known, annotation.getId(), null,
                !source.takesOver() || wanted.equals(ours) ? null : wanted));
    }

    // ---- New ones ----

    private List<Placed> place(MoonHighlightFinder finder, Map<MoonHighlightKey, MoonAnnotationRecord> unknown) {
        List<Placed> placed = new ArrayList<>();
        unknown.forEach((key, highlight) -> {
            Found found = finder.find(highlight);
            if (found.place() == null) {
                if (isToBeBrought(highlight)) {
                    leftOut.add(highlight.highlightedText(), found.failure());
                }
            } else if (highlight.highlightedText().length() > LONGEST_TEXT || highlight.noteText().length() > LONGEST_TEXT
                    || found.place().cfi().length() > LONGEST_CFI) {
                leaveOut(highlight, MoonHighlightProblem.TOO_LONG);
            } else {
                placed.add(new Placed(key, highlight, found.place()));
            }
        });
        return placed;
    }

    /** First those that Grimmory has at exactly the same place, as it can't have another one there. */
    private void match(MoonHighlightFinder finder, List<Placed> placed) {
        Map<String, Annotation> byCfi = annotations.stream().collect(Collectors.toMap(Annotation::getCfi, Function.identity()));
        Set<String> taken = annotations.stream().filter(this::isInMoon).map(Annotation::getCfi).collect(Collectors.toCollection(HashSet::new));
        List<Placed> others = new ArrayList<>();
        for (Placed each : placed) {
            Annotation there = byCfi.get(each.place().cfi());
            if (!taken.add(each.place().cfi())) {
                leaveOut(each.highlight(), MoonHighlightProblem.SAME_PLACE);
            } else if (there != null) {
                pair(each, there);
            } else {
                others.add(each);
            }
        }
        List<Annotation> free = annotations.stream().filter(annotation -> !taken.contains(annotation.getCfi()) && !knownByAnnotation.containsKey(annotation.getId())).toList();
        matchByText(finder, others, free);
    }

    /** Whether it is known as one that Moon+ still has. */
    private boolean isInMoon(Annotation annotation) {
        return Optional.ofNullable(knownByAnnotation.get(annotation.getId())).map(MoonHighlightKey::of).filter(inMoon::containsKey).isPresent();
    }

    /**
     * The ends of a passage can differ by a blank or the sign at the end of a sentence, and so do the CFIs. And Moon+'s text can lack what a stylesheet hides, which
     * Grimmory's has.
     */
    private void matchByText(MoonHighlightFinder finder, List<Placed> placed, List<Annotation> free) {
        Map<String, List<Annotation>> byText = free.stream().collect(Collectors.groupingBy(annotation -> HighlightText.key(annotation.getText())));
        Map<Placed, List<Annotation>> same = new LinkedHashMap<>();
        Map<Long, Integer> timesMeant = new HashMap<>();
        for (Placed each : placed) {
            List<Annotation> there = Stream.of(each.highlight().text(), finder.textInReader(each.place())).map(HighlightText::key).distinct()
                    .flatMap(text -> byText.getOrDefault(text, List.of()).stream())
                    .filter(annotation -> finder.find(annotation.getCfi(), annotation.getText()).filter(each.place()::overlaps).isPresent()).toList();
            same.put(each, there);
            there.forEach(annotation -> timesMeant.merge(annotation.getId(), 1, Integer::sum));
        }
        same.forEach((each, there) -> {
            if (there.isEmpty() && source.showsDeletions()) {
                noteAsDeleted(each);
            } else if (there.isEmpty()) {
                add(each);
            } else if (there.size() == 1 && timesMeant.get(there.getFirst().getId()) == 1) {
                pair(each, there.getFirst());
            } else {
                there.forEach(annotation -> unclear.add(annotation.getId()));
                leaveOut(each.highlight(), MoonHighlightProblem.AMBIGUOUS);
            }
        });
    }

    /**
     * The newer one's colour, style and note count, as if both had been changed. But a note is never lost to a highlight without one:
     * readsync brought highlights to the other side without their notes. One that was deleted here, and made anew, replaces Moon+'s.
     */
    private void pair(Placed found, Annotation annotation) {
        MoonHighlightContent theirs = MoonHighlightContent.inMoon(found.highlight());
        MoonHighlightContent ours = MoonHighlightContent.inGrimmory(annotation);
        MoonHighlightContent newer = isMoonNewer(found.highlight(), annotation) ? theirs.orNoteOf(ours) : ours.orNoteOf(theirs);
        MoonHighlightContent wanted = isDeletedHere(found.highlight()) ? ours : newer;
        if (ours.equals(theirs)) {
            paired++;
        } else if (wanted.equals(ours)) {
            kept.add(annotation.getId());
        } else {
            changed++;
        }
        settle(found.key(), theirs, ours, wanted, knownByAnnotation.get(annotation.getId()), annotation);
    }

    private void noteAsDeleted(Placed found) {
        if (!isDeletedHere(found.highlight()) && !isTextHere(found.highlight())) {
            deletedUnnoted.add(new Unnoted(found.key(), asItWas(requestFor(found))));
        }
    }

    private void add(Placed found) {
        if (!isToBeBrought(found.highlight())) {
            return;
        }
        MoonHighlightContent content = MoonHighlightContent.inMoon(found.highlight());
        steps.add(new Step(found.key(), content.lookHash(), content.noteHash(), null, null, requestFor(found), null));
        exact &= found.place().exact();
        added++;
    }

    /** Then it may not have been deleted at all, but only have been found at another place. */
    private boolean isTextHere(MoonAnnotationRecord highlight) {
        String text = HighlightText.key(highlight.text());
        return annotations.stream().map(annotation -> HighlightText.key(annotation.getText())).anyMatch(text::equals);
    }

    private static Annotation asItWas(CreateAnnotationRequest made) {
        return Annotation.builder().bookId(made.getBookId()).cfi(made.getCfi()).text(made.getText()).color(made.getColor()).style(made.getStyle()).note(made.getNote())
                .chapterTitle(made.getChapterTitle()).build();
    }

    private CreateAnnotationRequest requestFor(Placed found) {
        MoonHighlightContent content = MoonHighlightContent.inMoon(found.highlight());
        return CreateAnnotationRequest.builder().bookId(bookId).cfi(found.place().cfi()).text(found.highlight().highlightedText())
                .color(content.color()).style(content.style()).note(content.note().isEmpty() ? null : content.note())
                .chapterTitle(book.get().chapterTitle(found.key().chapter()).map(title -> LeftOutHighlights.start(title, LONGEST_TITLE)).orElse(null)).build();
    }

    private void leaveOut(MoonAnnotationRecord highlight, MoonHighlightProblem problem) {
        if (isToBeBrought(highlight)) {
            leftOut.add(highlight.highlightedText(), problem);
        }
    }

    private boolean isToBeBrought(MoonAnnotationRecord highlight) {
        return source.bringsNew() && !isDeletedHere(highlight);
    }
}
