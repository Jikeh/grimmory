package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonHighlightEntity;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One of the two things about a highlight that go their own way when it changes: the colour with the style, or the note. All by their
 * hashes.
 *
 * @param theirs   Moon+'s now
 * @param ours     Grimmory's now
 * @param last     the last one that both had, or that Grimmory had when it lost to a newer one of Moon+'s
 * @param replaced those that Grimmory replaced in Moon+'s file since the phone wrote it: what the phone may still have
 */
record MoonHighlightPart(String theirs, String ours, String last, Set<String> replaced) {

    private static final String SEPARATOR = " ";

    static MoonHighlightPart look(MoonHighlightEntity known, MoonHighlightContent theirs, MoonHighlightContent ours) {
        return new MoonHighlightPart(theirs.lookHash(), ours.lookHash(), known.getLookHash(), split(known.getReplacedLooks()));
    }

    static MoonHighlightPart note(MoonHighlightEntity known, MoonHighlightContent theirs, MoonHighlightContent ours) {
        return new MoonHighlightPart(theirs.noteHash(), ours.noteHash(), known.getNoteHash(), split(known.getReplacedNotes()));
    }

    private static Set<String> split(@Nullable String hashes) {
        return hashes == null ? Set.of() : Set.of(hashes.split(SEPARATOR));
    }

    /** Whether Moon+ has another one than the last. */
    boolean isNews() {
        return !theirs.equals(last);
    }

    /** Whether Grimmory has another one than the last. */
    boolean isChangedHere() {
        return !ours.equals(last);
    }

    /** Whether Moon+ and Grimmory differ in something that is news from Moon+. */
    boolean isConflicting() {
        return isNews() && !ours.equals(theirs);
    }

    /** Whether Grimmory sent one, and no file of the phone's has come since. */
    boolean isSent() {
        return !replaced.isEmpty();
    }

    /** Whether Moon+ has one that Grimmory had replaced. */
    boolean isReplaced() {
        return isNews() && replaced.contains(theirs);
    }

    /** Null for none, once Grimmory's is in Moon+'s file. */
    @Nullable String replacedOnceSent() {
        Set<String> all = Stream.concat(replaced.stream(), Stream.of(theirs)).filter(one -> !one.equals(ours)).collect(Collectors.toCollection(LinkedHashSet::new));
        return all.isEmpty() ? null : String.join(SEPARATOR, all);
    }

    /** Null for none. */
    @Nullable String replacedSoFar() {
        return replaced.isEmpty() ? null : String.join(SEPARATOR, replaced);
    }
}
