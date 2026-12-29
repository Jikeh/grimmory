package org.booklore.service.moonsync.emulator;

import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * Moon+'s notes: the {@code notes} table ({@code BookDb}), the open book's lists in memory, and the deleted-notes list
 * ({@code A.deletedNotes}).
 *
 * <p>The lists in memory matter because an import compares with them as they were before it started, which is how two
 * notes at one position can both disappear. Not emulated, both from {@code BookDb.getNotesHighlights}: when it loads them,
 * Moon+ merges highlights of the same text, length and colour that lie within 10 to 50 characters of each other, and a
 * book without notes takes over those of a file of the same name that is gone (also {@code BookDb.getBookmarks}).
 */
final class MoonNotes {

    private static final String LINE_BREAK = "<BR>";
    /** "Indent paragraph" and "trim blank space", as set on the phone the device findings come from. */
    private static final String INDENT = "indent:true";
    private static final String TRIM = "trim:true";
    private static final int RECORD_LINES = 16;
    private static final int SIZE_TOLERANCE = 100_000;
    private static final Comparator<MoonNote> READING_ORDER =
            Comparator.comparingInt(MoonNote::chapter).thenComparingInt(MoonNote::split).thenComparingLong(MoonNote::position);

    private final Clock clock;
    private final List<MoonNote> table = new ArrayList<>();
    private final List<MoonNote> deleted = new ArrayList<>();
    private List<MoonNote> highlights = new ArrayList<>();
    private List<MoonNote> bookmarks = new ArrayList<>();
    private int lastId;

    MoonNotes(Clock clock) {
        this.clock = clock;
    }

    /** {@code A.checkNotesHighlights}, {@code A.getBookmarks}: a note without a length is in neither list. */
    void load(MoonBook book) {
        highlights = new ArrayList<>(rows(book, note -> note.length() > 0).stream().sorted(READING_ORDER).toList());
        bookmarks = new ArrayList<>(rows(book, MoonNote::isBookmark).stream().sorted(READING_ORDER)
                .map(row -> MoonNote.bookmark(book, row.chapter(), row.split(), row.position(), row.length(), row.time(), row.bookmark()))
                .toList());
    }

    List<MoonNote> highlights() {
        return List.copyOf(highlights);
    }

    List<MoonNote> bookmarks() {
        return List.copyOf(bookmarks);
    }

    void clearDeleted() {
        deleted.clear();
    }

    /** {@code A.addNote}: the row gets the current time, and the one in memory got its time a moment before. */
    void addHighlight(MoonNote highlight) {
        highlights.add(highlight.withTime(highlight.time() - 1));
        insert(highlight);
    }

    /** {@code BookDb.addBookmark}. */
    void addBookmark(MoonNote bookmark) {
        bookmarks.add(bookmark);
        insert(bookmark);
    }

    /** {@code A.updateNote}: a new row with the current time; the one in memory keeps its old one. */
    void change(MoonNote highlight, MoonNote changed) {
        highlights.set(highlights.indexOf(highlight), changed);
        removeRow(changed);
        insert(changed.withTime(clock.millis()));
    }

    /** {@code A.updateBookmark}. */
    void renameBookmark(MoonNote bookmark, String name) {
        MoonNote changed = bookmark.withBookmark(name);
        bookmarks.set(bookmarks.indexOf(bookmark), changed);
        removeBookmarkRow(bookmark);
        insert(changed);
    }

    /** {@code A.removeNote}. Returns whether the highlight still had a row; an import may have deleted it. */
    boolean removeHighlight(MoonNote highlight) {
        highlights.remove(highlight);
        deleted.add(highlight);
        return removeRow(highlight);
    }

    /** {@code A.refreshNotes}: writes the book's highlights anew from the list in memory, one per position and length. */
    void rewriteHighlights(MoonBook book) {
        table.removeIf(row -> row.path().equalsIgnoreCase(book.path()) && !row.isBookmark());
        List<MoonNote> kept = new ArrayList<>();
        for (MoonNote highlight : highlights) {
            if (kept.stream().noneMatch(other -> other.isAtSamePlaceAs(highlight) && other.length() == highlight.length())) {
                kept.add(highlight);
            }
        }
        highlights = kept;
        highlights.forEach(this::insert);
    }

    /** {@code A.removeBookmark}. */
    void removeBookmark(MoonNote bookmark) {
        bookmarks.remove(bookmark);
        removeBookmarkRow(bookmark);
        deleted.add(bookmark);
    }

    /** {@code BookDb.exportNotesToText}, then {@code BookDb.deletedNotesToText}. */
    String export(MoonBook book) {
        StringBuilder text = new StringBuilder();
        List<MoonNote> rows = rows(book, note -> true);
        if (!rows.isEmpty()) {
            appendLines(text, book.sizeBytes(), INDENT, TRIM);
        }
        for (MoonNote row : rows) {
            appendLines(text, "#", row.id(), escape(row.title()), escape(row.path()), escape(book.key()), row.chapter(), row.split(),
                    row.position(), row.length(), row.color(), row.time(), escape(row.bookmark()), escape(row.note()),
                    escape(row.original()), flag(row.underline()), flag(row.strikethrough()), flag(row.squiggly()));
        }
        for (MoonNote note : deleted) {
            appendLines(text, "#", 0, 0, 0, 0, note.chapter(), note.split(), note.position(), 0, 0, note.time(), note.bookmark(),
                    note.note(), 0, 0, 0, MoonAnnotationRecord.DELETED_MARKER);
        }
        return text.toString();
    }

    /**
     * {@code BookDb.importNotesFromText}. Lines are read by position, so a record with a line too many is misread rather
     * than refused, and a number that isn't one ends the import with what was changed so far. In that case, and when
     * nothing was added or deleted, the lists in memory aren't reloaded ({@code Sync.extractSyncNotes}).
     */
    void importText(MoonBook book, String text) {
        List<String> lines = text.lines().toList();
        boolean changed = false;
        try {
            if (lines.isEmpty() || Math.abs(book.sizeBytes() - Integer.parseInt(lines.getFirst())) > SIZE_TOLERANCE) {
                return;
            }
            int line = 1;
            while (line < lines.size()) {
                if (lines.get(line).equals("#") && lines.size() - line >= RECORD_LINES) {
                    changed |= importRecord(book, lines, line);
                    line += RECORD_LINES;
                }
                line++;
            }
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            return;
        }
        if (changed) {
            load(book);
        }
    }

    private boolean importRecord(MoonBook book, List<String> lines, int start) {
        MoonNote cloud = new MoonNote(0, book.fileName(), book.path(),
                Integer.parseInt(lines.get(start + 5)), Integer.parseInt(lines.get(start + 6)), Long.parseLong(lines.get(start + 7)),
                Integer.parseInt(lines.get(start + 8)), Integer.parseInt(lines.get(start + 9)), Long.parseLong(lines.get(start + 10)),
                unescape(lines.get(start + 11)), unescape(lines.get(start + 12)), unescape(lines.get(start + 13)),
                Integer.parseInt(lines.get(start + 14)) > 0, Integer.parseInt(lines.get(start + 15)) > 0,
                lines.get(start + 16).startsWith("1"));
        boolean isDeletion = lines.get(start + 16).equals(MoonAnnotationRecord.DELETED_MARKER);
        // A bookmark is only compared with bookmarks, but a highlight with whatever is there first, bookmark or not.
        Predicate<MoonNote> isThere = row -> isSameSpot(row, cloud) && (!cloud.isBookmark() || row.isBookmark());
        MoonNote local = table.stream().filter(isThere).findFirst().orElse(null);
        if (local != null && !isDeletion && !cloud.differsFrom(local)) {
            return false;
        }
        if (local != null) {
            table.removeIf(isThere);
        }
        if (isDeletion) {
            return local != null;
        }
        if (isInMemory(cloud)) {
            return false;
        }
        insert(cloud.time() == 0 ? cloud.withTime(clock.millis()) : cloud);
        return true;
    }

    /** {@code BookDb.confirmNoteNotExistAgain}: looks in the lists from before the import. */
    private boolean isInMemory(MoonNote cloud) {
        if (cloud.isBookmark()) {
            return bookmarks.stream().anyMatch(local -> local.isAtSamePlaceAs(cloud) && local.bookmark().equals(cloud.bookmark())
                    && local.length() == cloud.length());
        }
        return highlights.stream().anyMatch(local -> local.isAtSamePlaceAs(cloud) && !local.differsFrom(cloud));
    }

    private List<MoonNote> rows(MoonBook book, Predicate<MoonNote> filter) {
        return table.stream().filter(note -> note.path().equalsIgnoreCase(book.path())).filter(filter).toList();
    }

    private void insert(MoonNote note) {
        table.add(note.withId(++lastId));
    }

    /** {@code BookDb.removeNote}: whatever is at the position goes when no row there has the same text. */
    private boolean removeRow(MoonNote highlight) {
        return table.removeIf(row -> isSameSpot(row, highlight) && row.original().equals(highlight.original()))
                || table.removeIf(row -> isSameSpot(row, highlight));
    }

    /** {@code BookDb.removeBookmark}. */
    private void removeBookmarkRow(MoonNote bookmark) {
        table.removeIf(row -> row.isBookmark() && isSameSpot(row, bookmark));
    }

    private static boolean isSameSpot(MoonNote one, MoonNote other) {
        return one.path().equalsIgnoreCase(other.path()) && one.isAtSamePlaceAs(other);
    }

    private static void appendLines(StringBuilder text, Object... lines) {
        for (Object line : lines) {
            text.append(line).append('\n');
        }
    }

    private static int flag(boolean value) {
        return value ? 1 : 0;
    }

    private static String escape(String value) {
        return value.replace("\n", LINE_BREAK);
    }

    private static String unescape(String line) {
        return line.replace(LINE_BREAK, "\n");
    }
}
