package org.booklore.service.moonsync.store;

import org.springframework.util.DigestUtils;

import java.time.Instant;
import java.util.Optional;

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

    private static final String POSITION = ".po";
    private static final String NOTES = ".an";

    /** Whether it had this content: it can be written again before it is read. */
    public boolean has(byte[] content) {
        return md5.equals(DigestUtils.md5DigestAsHex(content));
    }

    public static String positionName(String bookFileName) {
        return bookFileName + POSITION;
    }

    public static String notesName(String bookFileName) {
        return bookFileName + NOTES;
    }

    public static boolean isPosition(String name) {
        return name.endsWith(POSITION) && name.length() > POSITION.length();
    }

    public static boolean isNotes(String name) {
        return name.endsWith(NOTES) && name.length() > NOTES.length();
    }

    /** The name of the book's file, from that of its {@code .po} or {@code .an}; empty for any other file. */
    public static Optional<String> bookFileName(String name) {
        return isPosition(name) || isNotes(name)
                ? Optional.of(name.substring(0, name.length() - POSITION.length()))
                : Optional.empty();
    }
}
