package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * What each step from a Moon+ position to a place in Grimmory's reader comes to, for someone who wants to know why a place is
 * wrong. The steps after one that leads nowhere are null.
 *
 * @param failure why there is no {@code place}; null when there is one
 * @param detail  more about the failure, for whoever knows this library; mostly null
 */
public record MoonPlaceTrace(@Nullable Chapter chapter, @Nullable Chunk chunk, @Nullable Section section, @Nullable ReaderPosition place,
                             @Nullable Failure failure, @Nullable String detail) {

    /**
     * @param title  what the table of contents calls it, if that is known
     * @param files  what Moon+ put it together from, in its order; none when it only shows the title
     * @param chunks into how many Moon+ splits it; 0 when it can't be split
     */
    public record Chapter(@Nullable String title, List<File> files, int chunks) {
    }

    /**
     * A section of Grimmory's reader, in an EPUB a spine file.
     *
     * @param index    counted from 0
     * @param href     the file's path from the zip root, empty in a MOBI-family book
     * @param htmlFrom where in its HTML the chapter's part of it starts
     */
    public record File(int index, String href, int htmlFrom) {
    }

    /**
     * @param htmlStart      where it starts in the chapter's HTML
     * @param renderedLength of the text that Moon+ shows; a position further on is taken for its end
     * @param inexactFrom    where Moon+'s text stops being certain; null when all of it is
     * @param plainOffset    the position in the chunk's text as it is in the HTML
     */
    public record Chunk(int htmlStart, int htmlEnd, int renderedLength, @Nullable Integer inexactFrom, @Nullable String inexactReason, int plainOffset,
                        Excerpt text) {
    }

    /**
     * @param index  {@link File#index}
     * @param offset the position in the section's text
     * @param exact  false where Moon+'s text isn't certain
     */
    public record Section(int index, String href, int offset, boolean exact, Excerpt text) {
    }

    /** The text before a position and from there on. */
    public record Excerpt(String before, String after) {

        private static final int LENGTH = 80;

        static Excerpt of(String text, int offset) {
            int at = Math.min(offset, text.length());
            return new Excerpt(wellFormed(text.substring(Math.max(0, at - LENGTH), at)), wellFormed(text.substring(at, Math.min(text.length(), at + LENGTH))));
        }

        /** With a question mark for half a character, which can't be written out. */
        private static String wellFormed(String text) {
            return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        }
    }

    public enum Failure {
        /** Moon+ would number this book's chapters in a way that isn't known. */
        BOOK_UNSUPPORTED,
        NO_CHAPTER,
        /** Moon+ has such a chapter, but the book's table of contents doesn't say for certain which one that is. */
        NUMBER_UNCERTAIN,
        /** The chapter is in a file that isn't one of those the book is read in, so the reader never shows it. */
        OUTSIDE_BOOK,
        /** Moon+ would fail to split the chapter, or one of its files can't be read. */
        CHAPTER_UNREADABLE,
        NO_CHUNK,
        /** The text there isn't the book's: Moon+ added it, or the file has it in another way. */
        NOT_IN_BOOK,
        /** The section has the text, but the reader's CFIs can't lead there. */
        NO_CFI
    }

    static MoonPlaceTrace failed(Failure failure, @Nullable String detail) {
        return new MoonPlaceTrace(null, null, null, null, failure, detail);
    }
}
