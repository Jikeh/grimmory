package org.booklore.service.moonsync.emulator;

/**
 * One row of Moon+'s {@code notes} table: a highlight, or a bookmark when {@code bookmark} isn't empty
 * ({@code BookDb.NoteInfo}). Text is as the user sees it, with real line breaks.
 *
 * @param title the book's title on highlights made on the phone, its file name on bookmarks and imported notes
 */
public record MoonNote(int id, String title, String path, int chapter, int split, long position, int length, int color, long time,
                       String bookmark, String note, String original, boolean underline, boolean strikethrough, boolean squiggly) {

    /** The highlight colour in every device sample. */
    public static final int HIGHLIGHT_COLOR = 1996532479;
    /** Another one, for {@link MoonReader#changeColor}. */
    static final int OTHER_COLOR = 0x77FF8800;

    /** {@code BookDb.bookmarkToNote}: whatever else its row held, a bookmark has no note and the current highlight colour. */
    static MoonNote bookmark(MoonBook book, int chapter, int split, long position, int length, long time, String name) {
        return new MoonNote(0, book.fileName(), book.path(), chapter, split, position, length, HIGHLIGHT_COLOR, time, name, "", "",
                false, false, false);
    }

    MoonNote withId(int newId) {
        return new MoonNote(newId, title, path, chapter, split, position, length, color, time, bookmark, note, original, underline, strikethrough, squiggly);
    }

    MoonNote withTime(long newTime) {
        return new MoonNote(id, title, path, chapter, split, position, length, color, newTime, bookmark, note, original, underline, strikethrough, squiggly);
    }

    MoonNote withBookmark(String newBookmark) {
        return new MoonNote(id, title, path, chapter, split, position, length, color, time, newBookmark, note, original, underline, strikethrough, squiggly);
    }

    MoonNote withNote(String newNote) {
        return new MoonNote(id, title, path, chapter, split, position, length, color, time, bookmark, newNote, original, underline, strikethrough, squiggly);
    }

    MoonNote withColor(int newColor) {
        return new MoonNote(id, title, path, chapter, split, position, length, newColor, time, bookmark, note, original, underline, strikethrough, squiggly);
    }

    boolean isBookmark() {
        return !bookmark.isEmpty();
    }

    boolean isAt(int otherChapter, int otherSplit, long otherPosition) {
        return chapter == otherChapter && split == otherSplit && position == otherPosition;
    }

    boolean isAtSamePlaceAs(MoonNote other) {
        return isAt(other.chapter, other.split, other.position);
    }

    /** {@code BookDb.differentNote}: the highlighted text isn't compared. */
    boolean differsFrom(MoonNote other) {
        return !(bookmark.equals(other.bookmark) && note.equals(other.note) && color == other.color && squiggly == other.squiggly
                && strikethrough == other.strikethrough && underline == other.underline && position == other.position
                && length == other.length);
    }
}
