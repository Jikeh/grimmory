package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.store.MoonFile;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * A book in Moon+'s folder: its {@code .po}, its {@code .an} or both.
 *
 * @param name               the name of the book's file on the phone
 * @param positionModifiedAt when the {@code .po} was last written, or null without one
 * @param notesModifiedAt    when the {@code .an} was last written, or null without one
 * @param madeFor            the book file that Grimmory made it for, or gave it this name for, if Moon+ hasn't written to any of its files since: the
 *                           phone may have the book under another name. Null for any of Moon+'s
 */
public record MoonBookFile(String name, Instant positionModifiedAt, Instant notesModifiedAt, @Nullable Long madeFor) {

    public boolean madeHere() {
        return madeFor != null;
    }

    /**
     * The books behind a folder's files, by name. Other files are left out.
     *
     * @param madeFor for a file that is as Grimmory made it, the book file, as long as Moon+ isn't known to have the book by that name; null for any other
     */
    public static List<MoonBookFile> of(Collection<MoonFile> files, Function<MoonFile, @Nullable Long> madeFor) {
        Map<String, MoonBookFile> books = new TreeMap<>();
        for (MoonFile file : files) {
            MoonFile.bookFileName(file.name()).ifPresent(name -> books.merge(name,
                    MoonFile.isPosition(file.name())
                            ? new MoonBookFile(name, file.modifiedAt(), null, madeFor.apply(file))
                            : new MoonBookFile(name, null, file.modifiedAt(), madeFor.apply(file)),
                    MoonBookFile::merge));
        }
        return List.copyOf(books.values());
    }

    /** The two files of one book. */
    private MoonBookFile merge(MoonBookFile other) {
        return new MoonBookFile(name,
                positionModifiedAt != null ? positionModifiedAt : other.positionModifiedAt,
                notesModifiedAt != null ? notesModifiedAt : other.notesModifiedAt,
                Objects.equals(madeFor, other.madeFor) ? madeFor : null);
    }
}
