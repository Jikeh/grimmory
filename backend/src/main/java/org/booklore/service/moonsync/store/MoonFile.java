package org.booklore.service.moonsync.store;

import java.time.Instant;

/**
 * What the store knows about one of Moon+'s files without reading it.
 *
 * <p>Moon+ keeps two files per book, named after the book's file on the phone ({@code Cloud.getPositionFile},
 * {@code Cloud.getNoteFile}): {@code <book file name>.po} for the position and {@code <book file name>.an} for the
 * notes.
 *
 * @param name       the file's name in the sync folder
 * @param modifiedAt when its content was last written; Moon+ also writes content that hasn't changed
 * @param md5        lower-case hex MD5 of the content, as Google Drive reports it
 */
public record MoonFile(String name, Instant modifiedAt, String md5) {

    public static String positionName(String bookFileName) {
        return bookFileName + ".po";
    }

    public static String notesName(String bookFileName) {
        return bookFileName + ".an";
    }
}
