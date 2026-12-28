package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.store.MoonFile;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * A book in Moon+'s folder: its {@code .po}, its {@code .an} or both.
 *
 * @param name               the name of the book's file on the phone
 * @param positionModifiedAt when the {@code .po} was last written, or null without one
 * @param notesModifiedAt    when the {@code .an} was last written, or null without one
 * @param madeHere           whether there is only a {@code .po} that Grimmory made, and Moon+ hasn't written to it: the phone may have
 *                           the book under another name
 */
public record MoonBookFile(String name, Instant positionModifiedAt, Instant notesModifiedAt, boolean madeHere) {

    /**
     * The books behind a folder's files, by name. Other files are left out.
     *
     * @param madeHere whether a {@code .po} is as Grimmory made it
     */
    public static List<MoonBookFile> of(Collection<MoonFile> files, Predicate<MoonFile> madeHere) {
        Map<String, MoonBookFile> books = new TreeMap<>();
        for (MoonFile file : files) {
            MoonFile.bookFileName(file.name()).ifPresent(name -> books.merge(name,
                    MoonFile.isPosition(file.name())
                            ? new MoonBookFile(name, file.modifiedAt(), null, madeHere.test(file))
                            : new MoonBookFile(name, null, file.modifiedAt(), false),
                    MoonBookFile::merge));
        }
        return List.copyOf(books.values());
    }

    /** The two files of one book. Only Moon+ makes a {@code .an}. */
    private MoonBookFile merge(MoonBookFile other) {
        return new MoonBookFile(name,
                positionModifiedAt != null ? positionModifiedAt : other.positionModifiedAt,
                notesModifiedAt != null ? notesModifiedAt : other.notesModifiedAt, false);
    }
}
