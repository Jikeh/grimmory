package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonHighlightEntity;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One of the two things about a highlight that go their own way when it changes: the colour with the style, or the note. All by their
 * hashes.
 *
 * @param theirs   Moon+'s now
 * @param ours     Grimmory's now
 * @param last     the last one that both had, or that Grimmory had when it lost to a newer one of Moon+'s
 * @param sentTime the time that Moon+'s highlight got when Grimmory sent the last one, in milliseconds; null once a file of the phone's
 *                 has come since
 * @param replaced those that Grimmory replaced in Moon+'s file since the phone wrote it: what the phone may still have
 */
record MoonHighlightPart(String theirs, String ours, String last, @Nullable Long sentTime, Set<String> replaced) {

    private static final String SEPARATOR = " ";

    static MoonHighlightPart look(MoonHighlightEntity known, MoonHighlightContent theirs, MoonHighlightContent ours) {
        return new MoonHighlightPart(theirs.lookHash(), ours.lookHash(), known.getLookHash(), known.getLookSentTime(), split(known.getReplacedLooks()));
    }

    static MoonHighlightPart note(MoonHighlightEntity known, MoonHighlightContent theirs, MoonHighlightContent ours) {
        return new MoonHighlightPart(theirs.noteHash(), ours.noteHash(), known.getNoteHash(), known.getNoteSentTime(), split(known.getReplacedNotes()));
    }

    /** Of a highlight that Moon+ gets from Grimmory. */
    static MoonHighlightPart ofNew(String hash, long time) {
        return new MoonHighlightPart(hash, hash, hash, time, Set.of());
    }

    private static Set<String> split(@Nullable String hashes) {
        return hashes == null ? Set.of() : Set.of(hashes.split(SEPARATOR));
    }

    private static @Nullable String join(Set<String> hashes) {
        return hashes.isEmpty() ? null : String.join(SEPARATOR, hashes);
    }

    void putIntoLookOf(MoonHighlightEntity known) {
        known.setLookHash(last);
        known.setLookSentTime(sentTime);
        known.setReplacedLooks(join(replaced));
    }

    void putIntoNoteOf(MoonHighlightEntity known) {
        known.setNoteHash(last);
        known.setNoteSentTime(sentTime);
        known.setReplacedNotes(join(replaced));
    }

    /** Whether Moon+ has another one than the last. */
    boolean isNews() {
        return !theirs.equals(last);
    }

    /** Whether Grimmory has another one than the last. */
    boolean isChangedHere() {
        return !ours.equals(last);
    }

    /** Whether Moon+ has news, and Grimmory something else. */
    boolean isConflicting() {
        return isNews() && !ours.equals(theirs);
    }

    /** Whether Moon+ has what Grimmory sent, and the phone had not confirmed yet. */
    private boolean hasArrived() {
        return sentTime != null && !isNews();
    }

    /** Whether Moon+ has one that Grimmory had replaced there. */
    private boolean isReplaced() {
        return isNews() && replaced.contains(theirs);
    }

    /**
     * Whether Moon+ only has what Grimmory had replaced there because the phone hasn't seen that yet. It has when it got the other part, or
     * when nothing but this one can be what was changed on the phone since: then someone wanted the old one back.
     *
     * @param other the other part of the highlight
     * @param time  of Moon+'s highlight
     */
    boolean isOldCopy(MoonHighlightPart other, long time) {
        boolean isOtherChanged = other.isNews() && !other.isReplaced();
        return isReplaced() && (sentTime == null || time <= sentTime || !other.hasArrived() && isOtherChanged);
    }

    /**
     * Whether Moon+'s counts, and not Grimmory's. When only Moon+'s has changed it does, unless the phone hadn't seen the last one that
     * Grimmory sent, and changed its own before that.
     *
     * @param isMoonNewer whether the highlight was changed in Moon+ after any change to it in Grimmory
     */
    boolean isTheirs(MoonHighlightPart other, long time, boolean isMoonNewer) {
        if (!isNews() || isOldCopy(other, time)) {
            return false;
        }
        return isChangedHere() ? isMoonNewer : sentTime == null || other.hasArrived() || time > sentTime;
    }

    /** What is known once the highlight is sent, with Grimmory's part in it if that has changed and Moon+'s hasn't. */
    MoonHighlightPart onceSent(long time) {
        if (isNews() || !isChangedHere()) {
            return this;
        }
        Set<String> all = new LinkedHashSet<>(replaced);
        all.add(theirs);
        all.remove(ours);
        return new MoonHighlightPart(ours, ours, ours, time, all);
    }
}
