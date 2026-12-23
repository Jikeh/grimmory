package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.store.MoonFile;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A book in Moon+'s folder: its {@code .po}, its {@code .an} or both.
 *
 * @param name               the name of the book's file on the phone
 * @param positionModifiedAt when the {@code .po} was last written, or null without one
 * @param notesModifiedAt    when the {@code .an} was last written, or null without one
 */
public record MoonBookFile(String name, Instant positionModifiedAt, Instant notesModifiedAt) {

    /** The books behind a folder's files, by name. Other files are left out. */
    public static List<MoonBookFile> of(Collection<MoonFile> files) {
        Map<String, MoonBookFile> books = new TreeMap<>();
        for (MoonFile file : files) {
            MoonFile.bookFileName(file.name()).ifPresent(name -> books.merge(name,
                    MoonFile.isPosition(file.name())
                            ? new MoonBookFile(name, file.modifiedAt(), null)
                            : new MoonBookFile(name, null, file.modifiedAt()),
                    MoonBookFile::merge));
        }
        return List.copyOf(books.values());
    }

    private MoonBookFile merge(MoonBookFile other) {
        return new MoonBookFile(name,
                positionModifiedAt != null ? positionModifiedAt : other.positionModifiedAt,
                notesModifiedAt != null ? notesModifiedAt : other.notesModifiedAt);
    }
}
