package org.booklore.service.moonsync.position.epub;

import java.io.IOException;
import java.util.List;

/**
 * The files Moon+ finds in a book: those in an EPUB's zip ({@link ZipBookFiles}), or those its MOBI library makes of a
 * MOBI-family book. Moon+ reads both with the same code.
 */
public interface BookFiles {

    /** The paths of all files, in the order the book has them. */
    List<String> names();

    /**
     * @param name one of {@link #names}
     */
    byte[] read(String name) throws IOException;

    /**
     * The size of a file, unpacked.
     *
     * @param name one of {@link #names}
     */
    long size(String name);

    /** The size of the book itself. */
    long bookSize() throws IOException;
}
