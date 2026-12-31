package org.booklore.service.moonsync.store;

import java.util.List;
import java.util.Optional;

/**
 * Moon+'s sync folder: the {@code .po} and {@code .an} files Moon+ and Grimmory exchange. Files are addressed by
 * name and hold raw bytes; what they mean is up to {@code MoonPosition} and {@code MoonAnnotationFile}.
 *
 * <p>Moon+ writes to the folder at any time, so Grimmory writes with {@link #writeIfUnchanged}.
 *
 * <p>Moon+ only sees files that it made itself. So one that isn't there yet is made from a spare file, which Moon+ made
 * beforehand: see {@link #spareFiles}.
 *
 * <p>Every method can throw {@link MoonStoreException}.
 */
public interface MoonStore {

    /** Every file in the folder, in no particular order. */
    List<MoonFile> list();

    /** The file's current modified time and checksum, or empty when it doesn't exist. */
    Optional<MoonFile> find(String name);

    /** The file's content, or empty when it doesn't exist. */
    Optional<byte[]> read(String name);

    /** Creates the file or replaces its content. The modified time moves even when the content is the same. */
    MoonFile write(String name, byte[] content);

    /**
     * {@link #write}, unless the file changed since it was last seen: another modified time or checksum, or it was
     * created or deleted. It looks right before each time it sends the write, so only a change in the moment between goes
     * unnoticed.
     *
     * @param lastSeen the file when it was last listed, found or written; empty when it didn't exist
     * @return the file as written, or empty when it had changed and was left alone
     */
    Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen);

    /**
     * Gives a file another name and content in one step, so that Moon+ never finds it half done. Takes no spare file, and Moon+ goes on seeing it.
     *
     * @param lastSeen the file when it was last listed, found or written
     * @param name     the new one
     * @return the file as it is now, or empty when it had changed, or there was a file of the new name, and nothing was done
     */
    Optional<MoonFile> renameIfUnchanged(MoonFile lastSeen, String name, byte[] content);

    /** How many files can still be made. */
    int spareFiles();
}
