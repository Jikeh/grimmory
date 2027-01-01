package org.booklore.service.moonsync.position.format;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Moon+ {@code .an} file of a PDF, decompressed: the number of pages, one tagged record per highlight or bookmark ({@code PDFReader.pdfCreateTextFromNotes}),
 * and what was deleted since the book was opened, in the lines that other books have ({@code BookDb.deletedNotesToText}). When nothing is left but
 * deletions, the number of pages is missing, too.
 *
 * <p>Nothing in a record is escaped. Moon+ reads each field up to the next tag, so that a note with {@code #A7#} in it spoils its own record. Here the length of
 * the text, which start and end give, tells which tag is the right one. Records that stay as they were are written exactly as they were read.
 */
public final class MoonPdfAnnotationFile {

    private static final Pattern RECORD = Pattern.compile("#A\\*#(-?\\d{1,10})#A1#(-?\\d{1,19})#A2#(-?\\d{1,10})#A3#(-?\\d{1,10})#A4#(-?\\d{1,10})#A5#(-?\\d{1,10})#A6#");
    private static final String TEXT = "#A7#";
    private static final String BOOKMARK = "#A8#";
    private static final String END = "#A@#";
    private static final Pattern TAG = Pattern.compile("#(?=A[1-8*@]#)");
    private static final String DELETIONS = "#\n";

    private final @Nullable Integer pages;
    private final List<MoonPdfNote> notes;
    private final Map<MoonPdfNote, String> sources;
    private final String deletions;
    private final List<Deletion> deleted;

    /** A highlight that was deleted on the phone, by its place. Moon+ gives no text, and the time of the highlight, not of the deletion. */
    public record Deletion(int page, int start, int end, long time) {
    }

    private MoonPdfAnnotationFile(@Nullable Integer pages, List<MoonPdfNote> notes, Map<MoonPdfNote, String> sources, String deletions, List<Deletion> deleted) {
        this.pages = pages;
        this.notes = List.copyOf(notes);
        this.sources = sources;
        this.deletions = deletions;
        this.deleted = List.copyOf(deleted);
    }

    public static MoonPdfAnnotationFile of(int pages, List<MoonPdfNote> notes) {
        return new MoonPdfAnnotationFile(pages, notes, Map.of(), "", List.of());
    }

    /** @throws MoonFormatException when it isn't one */
    public static MoonPdfAnnotationFile parseText(String text) {
        if (text.startsWith(DELETIONS)) {
            return new MoonPdfAnnotationFile(null, List.of(), Map.of(), text, deletions(text));
        }
        Matcher record = RECORD.matcher(text);
        int deletionsAt = text.indexOf(DELETIONS);
        // Without any record it is one that Grimmory took the last highlight out of. Moon+ takes nothing from that (pdfCreateNotesFromText), and never writes it.
        int firstAt = record.find() ? record.start() : deletionsAt < 0 ? text.length() : deletionsAt;
        int pages = number(text.substring(0, firstAt), "number of pages");
        List<MoonPdfNote> notes = new ArrayList<>();
        Map<MoonPdfNote, String> sources = new HashMap<>();
        int at = firstAt;
        while (at < text.length() && !text.startsWith(DELETIONS, at)) {
            if (!record.find(at) || record.start() != at) {
                throw new MoonFormatException("PDF .an record " + (notes.size() + 1) + " doesn't start with its tags");
            }
            int end = endOfRecord(text, record.end());
            MoonPdfNote note = note(record, text.substring(record.end(), end), notes.size() + 1);
            notes.add(note);
            at = end + END.length();
            sources.putIfAbsent(note, text.substring(record.start(), at));
        }
        String deletions = text.substring(at);
        return new MoonPdfAnnotationFile(pages, notes, Map.copyOf(sources), deletions, deletions.isEmpty() ? List.of() : deletions(deletions));
    }

    /** The first end that something which can follow a record comes after: another one, deletions, or nothing. */
    private static int endOfRecord(String text, int from) {
        Matcher next = RECORD.matcher(text);
        for (int end = text.indexOf(END, from); end >= 0; end = text.indexOf(END, end + 1)) {
            int after = end + END.length();
            if (after == text.length() || text.startsWith(DELETIONS, after) || next.region(after, text.length()).lookingAt()) {
                return end;
            }
        }
        throw new MoonFormatException("PDF .an file ends within a record");
    }

    private static MoonPdfNote note(Matcher record, String rest, int number) {
        int bookmarkTag = rest.lastIndexOf(BOOKMARK);
        // Older versions of Moon+ wrote none (pdfCreateNotesFromText).
        String noteAndText = bookmarkTag < 0 ? rest : rest.substring(0, bookmarkTag);
        int start = number(record.group(3), "start");
        int end = number(record.group(4), "end");
        int textTag = noteAndText.length() - (end - start + 1) - TEXT.length();
        if (textTag < 0 || !noteAndText.startsWith(TEXT, textTag)) {
            textTag = noteAndText.indexOf(TEXT);
        }
        if (textTag < 0) {
            throw new MoonFormatException("PDF .an record " + number + " has no text field");
        }
        try {
            return new MoonPdfNote(number(record.group(1), "page"), Long.parseLong(record.group(2)), start, end, number(record.group(5), "color"), number(record.group(6), "type"),
                    noteAndText.substring(0, textTag), noteAndText.substring(textTag + TEXT.length()), bookmarkTag < 0 ? "" : rest.substring(bookmarkTag + BOOKMARK.length()));
        } catch (NumberFormatException e) {
            throw new MoonFormatException("PDF .an record " + number + " has a time that is no number", e);
        }
    }

    private static List<Deletion> deletions(String text) {
        return MoonAnnotationFile.parseText(text).records().stream().filter(each -> each.isDeleted() && each.bookmark().isEmpty())
                .map(each -> new Deletion(Math.toIntExact(each.offset()), each.chapter(), each.split(), each.time())).toList();
    }

    private static int number(String value, String name) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new MoonFormatException("PDF .an " + name + " is no number: \"" + (value.length() > 40 ? value.substring(0, 40) : value) + "\"", e);
        }
    }

    /** Pages of the PDF on the phone. Empty when only deletions are left. */
    public OptionalInt pages() {
        return pages == null ? OptionalInt.empty() : OptionalInt.of(pages);
    }

    /**
     * Whether Moon+ found no highlights when it uploaded them, and so says nothing of those that it has. One that has a number of pages and no highlights is Grimmory's, which took the last one
     * out.
     */
    public boolean isOnlyDeletions() {
        return pages == null;
    }

    /** Highlights and bookmarks, in the order of the file. Moon+ can write the same one twice. */
    public List<MoonPdfNote> notes() {
        return notes;
    }

    public List<Deletion> deleted() {
        return deleted;
    }

    /** @param pages of the PDF, without which Moon+ takes nothing from the file */
    public MoonPdfAnnotationFile with(int pages, List<MoonPdfNote> notes) {
        return new MoonPdfAnnotationFile(pages, notes, sources, deletions, deleted);
    }

    /** What Moon+ can read back of a note: no tags, as it has no way to escape them. */
    public static String withoutTags(String note) {
        return TAG.matcher(note).replaceAll("# ");
    }

    public String toText() {
        StringBuilder text = new StringBuilder().append(Objects.requireNonNull(pages, "A file without records has no number of pages"));
        for (MoonPdfNote note : notes) {
            String source = sources.get(note);
            text.append(source != null ? source : layout(note));
        }
        return text.append(deletions).toString();
    }

    public byte[] toBytes() {
        return MoonAnnotationFile.pack(toText());
    }

    private static String layout(MoonPdfNote note) {
        return "#A*#" + note.page() + "#A1#" + note.time() + "#A2#" + note.start() + "#A3#" + note.end() + "#A4#" + note.color() + "#A5#" + note.type()
                + "#A6#" + withoutTags(note.note()) + TEXT + withoutTags(note.text()) + BOOKMARK + withoutTags(note.bookmark()) + END;
    }
}
