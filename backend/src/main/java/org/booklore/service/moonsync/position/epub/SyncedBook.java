package org.booklore.service.moonsync.position.epub;

import java.util.List;
import java.util.Optional;

/**
 * A book as Moon+ and Grimmory's reader each have it. Moon+ counts its positions in HTML files. The reader shows sections,
 * and the first step of a CFI is a section's number. In an EPUB, both are its spine files ({@link SyncedEpub}). Of a
 * MOBI-family book, each app makes its own.
 */
public interface SyncedBook {

    /**
     * What a section of the reader has.
     *
     * @param text    the reader's tree, which its CFIs count in, and its text
     * @param written that text, and where it is written in the part of Moon+'s file that is this section
     * @param exact   false when the reader's text isn't certain, so that a place can be some characters off
     */
    record Section(ChapterText text, WrittenText written, boolean exact) {
    }

    /** {@code [start, end)} of a file of Moon+'s, as HTML that isn't parsed yet, is what the reader has in {@code section}. */
    record Part(int start, int end, int section) {

        /** All of a file. */
        public static Part whole(int section) {
            return new Part(0, Integer.MAX_VALUE, section);
        }
    }

    EpubPackage moonFiles();

    /** The parts of one of Moon+'s files, in order, each starting where the one before it ends. */
    List<Part> partsOf(int file);

    int sectionCount();

    /** The start of every CFI in the section ({@code /6/8}). */
    String cfi(int section);

    /** What Grimmory stores with a CFI in the section: the file's path in an EPUB, nothing in other books. */
    String href(int section);

    /** What the section counts for in the reader's percentage. */
    long size(int section);

    /** Empty when it can't be read. */
    Optional<Section> section(int section);

    /** Whether a CFI in the section leads to the same text in the reader as here. */
    boolean hasPlaces(int section);
}
