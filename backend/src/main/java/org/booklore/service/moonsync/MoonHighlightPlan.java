package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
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
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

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

    /**
     * About the file of Moon+'s that the highlights are from.
     *
     * @param takesOver whether anything may be made or changed in Grimmory
     * @param hasNews   whether Moon+'s file can have highlights that weren't brought over yet; those it had before were deleted here
     * @param isOurs    whether Grimmory wrote the file, so that it doesn't show what the phone has
     */
    record Source(boolean takesOver, boolean hasNews, boolean isOurs) {

        boolean bringsNew() {
            return takesOver && hasNews;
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

    /** A highlight of Moon+'s that nothing is known of, and its place in Grimmory. */
    private record Placed(MoonHighlightKey key, MoonAnnotationRecord highlight, ReaderSelection place) {
    }

    private final long bookId;
    private final List<Annotation> annotations;
    private final Supplier<MoonCfiConverter> book;
    private final BiPredicate<MoonAnnotationRecord, Annotation> isMoonNewer;
    private final Map<MoonHighlightKey, MoonAnnotationRecord> inMoon;
    private final Map<Long, MoonHighlightEntity> knownByAnnotation;
    private final Source file;

    private final List<Step> steps = new ArrayList<>();
    private final List<MoonHighlightEntity> arrived = new ArrayList<>();
    private final Set<Long> unclear = new HashSet<>();
    private final Set<Long> kept = new HashSet<>();
    private final LeftOutHighlights leftOut = new LeftOutHighlights();
    private int added;
    private int changed;
    private int replaced;
    private int paired;
    private boolean exact = true;

    private MoonHighlightPlan(long bookId, List<MoonAnnotationRecord> records, List<MoonHighlightEntity> known, List<Annotation> annotations,
                              Supplier<MoonCfiConverter> book, BiPredicate<MoonAnnotationRecord, Annotation> isMoonNewer, Source file) {
        this.file = file;
        this.bookId = bookId;
        this.annotations = annotations;
        this.book = book;
        this.isMoonNewer = isMoonNewer;
        this.inMoon = highlightsOf(records);
        this.knownByAnnotation = known.stream().collect(Collectors.toMap(MoonHighlightEntity::getAnnotationId, Function.identity()));
    }

    /**
     * @param records     of Moon+'s file: its bookmarks and deleted notes are left alone
     * @param known       of the last time
     * @param annotations Grimmory's of the book, with every one that is {@code known}
     * @param book        only read when there is a highlight that isn't known yet
     * @param isMoonNewer whether a highlight was changed in Moon+ after one of Grimmory's was
     * @throws RuntimeException when the book can't be read
     */
    static MoonHighlightPlan of(long bookId, List<MoonAnnotationRecord> records, List<MoonHighlightEntity> known, List<Annotation> annotations,
                                Supplier<MoonCfiConverter> book, BiPredicate<MoonAnnotationRecord, Annotation> isMoonNewer, Source file) {
        MoonHighlightPlan plan = new MoonHighlightPlan(bookId, records, known, annotations, book, isMoonNewer, file);
        plan.work(known);
        return plan;
    }

    List<Step> steps() {
        return steps;
    }

    /** Those that Grimmory sent, and that Moon+'s own file now has as they were sent. */
    List<MoonHighlightEntity> arrived() {
        return arrived;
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
        return new MoonHighlightChanges(added, changed, replaced, kept.size(), paired, leftOut.count(), leftOut.examples());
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
        records.stream().filter(record -> record.isHighlight() && record.length() > 0 && !HighlightText.key(record.text()).isEmpty())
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
        if (!unknown.isEmpty() && (file.bringsNew() || !annotations.stream().allMatch(this::isInMoon))) {
            MoonHighlightFinder finder = new MoonHighlightFinder(book.get());
            match(finder, place(finder, unknown));
        }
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
            if (before.getSent() != null && !file.isOurs()) {
                arrived.add(before);
            }
            return;
        }
        if (file.takesOver() && theirs.note().length() > LONGEST_TEXT) {
            leaveOut(highlight, MoonHighlightProblem.TOO_LONG);
            return;
        }
        boolean moonNewer = isMoonNewer.test(highlight, annotation);
        boolean isNew = before.getSent() == MoonSentHighlight.NEW;
        boolean isUntouched = Objects.equals(before.getReplacedTime(), highlight.time());
        // Someone can have highlighted the same passage on the phone before it got this one, and a note isn't lost to one without.
        boolean lacksNote = isNew && theirs.note().isEmpty();
        boolean isLookOld = isOldCopy(look, note, isUntouched, moonNewer);
        boolean isNoteOld = lacksNote || isOldCopy(note, look, isUntouched, moonNewer);
        // The phone needn't have seen what was sent. A new highlight it has, unless it made one of the same passage itself.
        boolean isItsOwn = isNew && look.isNews() && note.isNews();
        boolean takesLook = look.isNews() && !isLookOld && (!look.isSent() && !isItsOwn && !look.isChangedHere() || moonNewer);
        boolean takesNote = note.isNews() && !isNoteOld && (!note.isSent() && !isItsOwn && !note.isChangedHere() || moonNewer);
        MoonHighlightContent wanted = (takesLook ? theirs : ours).withNote(takesNote ? theirs.note() : ours.note());
        if (takesLook && look.isConflicting() && look.isChangedHere() || takesNote && note.isConflicting() && note.isChangedHere()) {
            replaced++;
        } else if (!wanted.equals(ours)) {
            changed++;
        } else if (look.isConflicting() && !isLookOld || note.isConflicting() && !isNoteOld) {
            kept.add(annotation.getId());
        }
        settle(key, theirs, ours, wanted, before, annotation);
    }

    /**
     * Whether Moon+ only has what Grimmory had replaced there because the phone hasn't seen that yet. It has when it got the other part, or
     * when nothing but this one can be what was changed on the phone since: then someone wanted the old one back.
     */
    private static boolean isOldCopy(MoonHighlightPart part, MoonHighlightPart other, boolean isUntouched, boolean moonNewer) {
        boolean hasSeen = other.isSent() && !other.isNews();
        boolean isOtherChanged = other.isNews() && !other.isReplaced();
        return part.isReplaced() && (isUntouched || !hasSeen && (!moonNewer || isOtherChanged));
    }

    /**
     * What isn't taken over, because nothing may come to Grimmory, stays news of Moon+'s, and wins as long as Grimmory's doesn't change
     * again.
     *
     * @param wanted what both are to have
     */
    private void settle(MoonHighlightKey key, MoonHighlightContent theirs, MoonHighlightContent ours, MoonHighlightContent wanted,
                        @Nullable MoonHighlightEntity known, Annotation annotation) {
        boolean isLookSettled = file.takesOver() || wanted.lookHash().equals(ours.lookHash());
        boolean isNoteSettled = file.takesOver() || wanted.note().equals(ours.note());
        steps.add(new Step(key, (isLookSettled ? theirs : ours).lookHash(), (isNoteSettled ? theirs : ours).noteHash(), known, annotation.getId(), null,
                !file.takesOver() || wanted.equals(ours) ? null : wanted));
    }

    // ---- New ones ----

    private List<Placed> place(MoonHighlightFinder finder, Map<MoonHighlightKey, MoonAnnotationRecord> unknown) {
        List<Placed> placed = new ArrayList<>();
        unknown.forEach((key, highlight) -> {
            Found found = finder.find(highlight);
            if (found.place() == null) {
                if (file.bringsNew()) {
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

    /** The ends of a passage can differ by a blank or the sign at the end of a sentence, and so do the CFIs. */
    private void matchByText(MoonHighlightFinder finder, List<Placed> placed, List<Annotation> free) {
        Map<String, List<Annotation>> byText = free.stream().collect(Collectors.groupingBy(annotation -> HighlightText.key(annotation.getText())));
        Map<Placed, List<Annotation>> same = new LinkedHashMap<>();
        Map<Long, Integer> timesMeant = new HashMap<>();
        for (Placed each : placed) {
            List<Annotation> there = byText.getOrDefault(HighlightText.key(each.highlight().text()), List.of()).stream()
                    .filter(annotation -> finder.find(annotation.getCfi(), annotation.getText()).filter(each.place()::overlaps).isPresent()).toList();
            same.put(each, there);
            there.forEach(annotation -> timesMeant.merge(annotation.getId(), 1, Integer::sum));
        }
        same.forEach((each, there) -> {
            if (there.isEmpty()) {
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
     * readsync brought highlights to the other side without their notes.
     */
    private void pair(Placed found, Annotation annotation) {
        MoonHighlightContent theirs = MoonHighlightContent.inMoon(found.highlight());
        MoonHighlightContent ours = MoonHighlightContent.inGrimmory(annotation);
        boolean moonNewer = isMoonNewer.test(found.highlight(), annotation);
        MoonHighlightContent wanted = moonNewer ? theirs.orNoteOf(ours) : ours.orNoteOf(theirs);
        if (ours.equals(theirs)) {
            paired++;
        } else if (wanted.equals(ours)) {
            kept.add(annotation.getId());
        } else {
            changed++;
        }
        settle(found.key(), theirs, ours, wanted, knownByAnnotation.get(annotation.getId()), annotation);
    }

    private void add(Placed found) {
        if (!file.bringsNew()) {
            return;
        }
        MoonHighlightContent content = MoonHighlightContent.inMoon(found.highlight());
        CreateAnnotationRequest request = CreateAnnotationRequest.builder().bookId(bookId).cfi(found.place().cfi()).text(found.highlight().highlightedText())
                .color(content.color()).style(content.style()).note(content.note().isEmpty() ? null : content.note())
                .chapterTitle(book.get().chapterTitle(found.key().chapter()).map(title -> LeftOutHighlights.start(title, LONGEST_TITLE)).orElse(null)).build();
        steps.add(new Step(found.key(), content.lookHash(), content.noteHash(), null, null, request, null));
        exact &= found.place().exact();
        added++;
    }

    private void leaveOut(MoonAnnotationRecord highlight, MoonHighlightProblem problem) {
        if (file.bringsNew()) {
            leftOut.add(highlight.highlightedText(), problem);
        }
    }
}
