package org.booklore.service.moonsync.emulator;

import org.booklore.service.moonsync.store.MoonStore;

/**
 * Moon+ Reader on a phone, as far as cloud sync is concerned. {@link EmulatedMoonReader} is the test double; the
 * same scenarios can drive the real app through {@code tools/moon-device}, whose commands have the names used here.
 * What Moon+ uploaded is read from the {@link MoonStore}.
 *
 * <p>One book is open at a time, and every action but {@link #open}, {@link #restart} and {@link #forceStop} needs one.
 */
public interface MoonReader {

    enum TurnDirection { NEXT, PREV }

    enum DeleteWay {
        /** The trash bin in the small popup on a highlight. */
        TRASH_BIN,
        /** The Delete button of the note popup, which only a highlight with a note has. */
        NOTE_POPUP
    }

    enum SyncDownMode {
        /** The reader bar's "Sync from cloud". */
        FORCED,
        /** Closing and opening the book. */
        NORMAL
    }

    enum PromptAnswer { OK, CANCEL }

    /** Opens a book at its last position and, unless sync is manual, syncs down. */
    void open(MoonBook book);

    /** Leaves the reader and, unless sync is manual, syncs up. */
    void close();

    /** Kills the app without giving it a chance to save or sync. */
    void forceStop();

    /** {@link #forceStop}, then {@link #open}. */
    default void restart(MoonBook book) {
        forceStop();
        open(book);
    }

    /** Leaves the open book for another app: syncs up, unless sync is manual. */
    void pause();

    /** Comes back from the other app: syncs down, unless sync is manual. */
    void resume();

    /** {@link #pause}, then {@link #resume}, as a dictionary opened by a long-press does. */
    default void pauseAndResume() {
        pause();
        resume();
    }

    /** Goes to the page's chapter through the chapter list, then turns pages until the page shows. */
    void readTo(MoonPage page);

    /** Turns one page, after which the given page shows. */
    void turn(TurnDirection direction, MoonPage page);

    /** Highlights a passage in the current style; an empty note means none. */
    void addHighlight(MoonPassage passage, String note);

    /** Replaces the note of the highlight on a passage. */
    void editNote(MoonPassage passage, String note);

    /** Gives the highlight on a passage another colour, whichever, and leaves the rest as it is. */
    void changeColor(MoonPassage passage);

    void deleteHighlight(MoonPassage passage, DeleteWay way);

    /** Adds a bookmark at the current page, from the Bookmarks panel. */
    void addBookmark(String name);

    /** Renames the bookmark. */
    void editBookmark(String name, String newName);

    /** Deletes every highlight and bookmark whose text, note or name contains the text, from the Bookmarks panel. */
    void deleteListed(String text);

    /** The reader bar's "Sync to cloud". */
    void syncUp();

    void syncDown(SyncDownMode mode);

    /** Whether Moon+ is asking to jump to the cloud's position. Until answered, nothing else in the reader works. */
    boolean isPromptShown();

    void answerPrompt(PromptAnswer answer);
}
